package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.feature.recipetree.core.util.ToolWear;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.advancedjei.AdvancedJEI;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.network.PacketDistributor;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Mod.EventBusSubscriber(modid = AdvancedJEI.MODID)
public final class CraftTasks {
    private static final Map<UUID, Deque<CraftTasks>> TASKS = new HashMap<>();
    private static final ForgeConfigSpec.Builder SPEC = new ForgeConfigSpec.Builder();
    private static final ForgeConfigSpec.BooleanValue ENABLED = SPEC.define("automaticCrafting", true);
    private static final ForgeConfigSpec.BooleanValue COMBINED = SPEC
        .comment("Settle many equal crafts at once. Much faster for large orders, but other mods see a single",
            "crafting event for all of them. Turn this off if they grant something for every craft.")
        .define("combinedCrafting", true);
    // No delay between batches. Yield between operations to bound main-thread work.
    private static final long WORK_NANOS = 2_000_000L;
    private static final long SERVER_TICK_BUDGET_NANOS = 3_000_000L;
    private static int budgetTick = Integer.MIN_VALUE;
    private static long remainingTickBudget = SERVER_TICK_BUDGET_NANOS;
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();

    private static final ForgeConfigSpec CONFIG = SPEC.build();

    // Forge synchronizes SERVER specs on login. The server also checks each tick.
    public static boolean allowsAutomation() {
        return CONFIG.isLoaded() && ENABLED.get();
    }

    public static void register() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.SERVER, CONFIG);
    }

    private final AbstractContainerMenu menu;
    private final CraftNetwork.Request request;
    private CraftPlanner planner;
    private final CookingMachine machine = new CookingMachine();
    private long produced;
    private int replans;
    private boolean started;

    private CraftTasks(ServerPlayer player, CraftNetwork.Request request) {
        this.menu = player.containerMenu;
        this.request = request;
    }

    static void start(ServerPlayer player, CraftNetwork.Request request) {
        if (player == null) return;
        var queue = TASKS.get(player.getUUID());
        if (!ENABLED.get() || request.menu() != player.containerMenu.containerId
            || !TreeAmounts.validOrder(request.target()) || request.nodes().isEmpty()
            || (queue != null && (queue.size() >= CraftNetwork.MAX_QUEUE
                || queue.stream().anyMatch(task -> task.request.id() == request.id())))) {
            reply(player, request.id(), 0, CraftStop.REFUSED);
            return;
        }
        TASKS.computeIfAbsent(player.getUUID(), key -> new ArrayDeque<>()).addLast(new CraftTasks(player, request));
    }

    static void cancel(ServerPlayer player, int id) {
        if (player == null) return;
        var queue = TASKS.get(player.getUUID());
        if (queue == null) return;
        queue.removeIf(task -> {
            if (task.request.id() != id) return false;
            task.close();
            return true;
        });
        if (queue.isEmpty()) TASKS.remove(player.getUUID());
    }

    @SubscribeEvent
    public static void tick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.player instanceof ServerPlayer player)) return;
        var queue = TASKS.get(player.getUUID());
        if (queue == null) return;
        int serverTick = player.serverLevel().getServer().getTickCount();
        if (serverTick != budgetTick) {
            budgetTick = serverTick;
            remainingTickBudget = SERVER_TICK_BUDGET_NANOS;
        }
        if (remainingTickBudget <= 0L) return;
        long slice = Math.min(WORK_NANOS, Math.max(250_000L, remainingTickBudget / Math.max(1, TASKS.size())));
        long startNanos = System.nanoTime();
        CraftTasks task = queue.getFirst();
        CraftStop stop;
        try {
            stop = task.run(player, startNanos + slice);
        } catch (RuntimeException error) {
            LOG.warn("Stopping automatic crafting for {}", player.getUUID(), error);
            stop = CraftStop.ERROR;
        } finally {
            remainingTickBudget -= Math.max(0L, System.nanoTime() - startNanos);
        }
        if (stop != CraftStop.DONE || (task.planner.ready() && task.planner.operations.isEmpty())) {
            queue.removeFirst().close();
            if (queue.isEmpty()) TASKS.remove(player.getUUID());
            player.containerMenu.broadcastChanges();
            reply(player, task.request.id(), task.produced, stop);
        }
    }

    // DONE also means that there is more to do in the next tick.
    private CraftStop run(ServerPlayer player, long deadline) {
        boolean again = false;
        do {
            if (!ENABLED.get()) return CraftStop.REFUSED;
            if (!player.isAlive() || player.isSpectator()) return CraftStop.PLAYER;
            if (player.containerMenu != menu || !menu.stillValid(player)) return CraftStop.MENU;
            if (!menu.getCarried().isEmpty()) return CraftStop.CURSOR;
            if (planner == null) planner = new CraftPlanner(player, request);
            if (!planner.ready()) {
                if (!planner.advance(player, deadline)) return planner.stop();
                if (!planner.ready() || System.nanoTime() - deadline >= 0) return CraftStop.DONE;
            }
            if (!started) {
                if (!planner.inventoryUnchanged(player)) {
                    if (++replans > 2) return CraftStop.INVENTORY_CHANGED;
                    planner = new CraftPlanner(player, request);
                    return CraftStop.DONE;
                }
                started = true;
            }
            var op = planner.operations.peek();
            if (op == null) break;
            if (player.serverLevel().getRecipeManager().byKey(op.recipe().getId()).orElse(null) != op.recipe()) return CraftStop.RELOADED;
            boolean tools = op.tools() != 0;
            boolean combined = planner.station != null && (tools || op.times() > 1 && op.batchable()) && COMBINED.get()
                && VanillaCraft.ordinary(menu, planner.station);
            int count = planner.station == null || tools && !combined ? 1 : combined ? VanillaCraft.combinedSize(player, op)
                : VanillaCraft.batchSize(player, menu, planner);
            int amount = planner.station == null ? machine.tick(player, menu, op)
                : combined || tools ? VanillaCraft.craftCombined(player, menu, planner.station, op, count)
                : VanillaCraft.craft(player, menu, planner.station, op, count);
            if (amount < 0) return CraftStop.of(amount);
            if (amount == 0) break;
            if (tools) count = amount / op.output().getCount();
            // One more craft in this tick shows whether a new tool can be settled for many crafts at once.
            again = tools && !again && op.inputs().stream().anyMatch(ToolWear::undecided);
            if (op.target()) produced += amount;
            if (op.times() > 1) {
                planner.operations.remove();
                if (op.times() > count) planner.operations.addFirst(op.times(op.times() - count));
            } else {
                for (int i = 0; i < count; i++) planner.operations.remove();
            }
        } while (!planner.operations.isEmpty() && (again || System.nanoTime() - deadline < 0));
        return CraftStop.DONE;
    }

    private void close() { if (planner != null) planner.cancel(); }

    private static void reply(ServerPlayer player, int id, long produced, CraftStop stop) {
        CraftNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new CraftNetwork.Result(id, produced, stop));
    }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        var queue = TASKS.remove(player.getUUID());
        if (queue != null) queue.forEach(CraftTasks::close);
    }

    @SubscribeEvent
    public static void reload(net.minecraftforge.event.OnDatapackSyncEvent event) {
        if (event.getPlayer() == null) ServerRecipeIndex.reset();
    }

    @SubscribeEvent
    public static void stop(ServerStoppedEvent event) {
        TASKS.values().forEach(queue -> queue.forEach(CraftTasks::close));
        TASKS.clear();
        budgetTick = Integer.MIN_VALUE;
        remainingTickBudget = SERVER_TICK_BUDGET_NANOS;
        ServerRecipeIndex.reset();
    }
}
