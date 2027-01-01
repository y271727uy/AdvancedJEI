package com.y271727uy.advancedjei.feature.recipetree.transfer;

import com.y271727uy.advancedjei.feature.recipetree.server.CraftStop;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.advancedjei.feature.recipetree.core.model.CraftStep;
import com.y271727uy.advancedjei.feature.recipetree.server.AutoCraftRegistry;
import com.y271727uy.advancedjei.feature.recipetree.server.CraftNetwork;
import com.y271727uy.advancedjei.feature.recipetree.server.CraftTasks;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.TreeInventory;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.CandidateSupply;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTreeNode;
import java.util.ArrayDeque;

import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;

import com.y271727uy.advancedjei.config.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;

/** Manual JEI transfers and server-authoritative automatic crafting. */
public final class RecipeTreeTransfer {
    private static Component missingMessage;
    private static int sequence;
    private static final java.util.Set<Integer> queued = new java.util.LinkedHashSet<>();
    private static AbstractContainerMenu serverMenu;
    private static Object connection;
    private static Object level;
    private static final ArrayDeque<Preparation> preparing = new ArrayDeque<>();

    private static final class Preparation {
        final RecipeTree source;
        final RecipeTreeNode root;
        final PlannerAmount batches;
        final CraftStep step;
        final long recipes = CandidateSupply.recipeGeneration();
        RecipeTree.Opening opening;
        CraftHints hints;
        CraftNetwork.Request.Encoder encoder;

        Preparation(RecipeTree source, CraftStep step) {
            this.source = source;
            root = source.root();
            batches = source.batches();
            this.step = step;
        }

        boolean current() {
            return recipes == CandidateSupply.recipeGeneration() && source == RecipeTreeSession.craftingTree()
                && root == source.root() && batches.equals(source.batches()) && !RecipeTreeSession.rebuilding(source);
        }

        boolean advance(long deadline) {
            if (opening == null) {
                TreeInventory.refreshInventory();
                opening = source.requestFor(step);
                if (opening == null) return true;
            }
            if (hints == null) {
                var order = opening.advance(deadline);
                if (order == null) return false;
                hints = new CraftHints(order);
            }
            if (encoder == null) {
                var nodes = hints.advance(deadline);
                if (nodes == null) return false;
                if (nodes.isEmpty()) return true;
                int next = sequence + 1;
                if (next == 0) next++;
                encoder = new CraftNetwork.Request.Encoder(new CraftNetwork.Request(
                    next, serverMenu.containerId, TreeAmounts.order(step.total()), nodes));
            }
            if (!encoder.advance(deadline)) return false;
            TreeInventory.refreshInventory();
            if (opening.inputsChanged()) {
                opening = null;
                hints = null;
                encoder = null;
                return false;
            }
            return true;
        }
    }

    private RecipeTreeTransfer() {
    }

    public static Component failureMessage() {
        return missingMessage != null ? missingMessage : Component.translatable("advancedjei.chain.failed");
    }

    public static void cancel() {
        cancelQueue();
    }

    public static void beforeContainerClose(AbstractContainerMenu menu) {
        if (menu == serverMenu) cancelQueue();
    }

    public static boolean transfer(CraftStep step, boolean recursive) {
        return transfer(step, recursive, false);
    }

    /**
     * Transfers a recipe tree step. {@code maxTransfer} mirrors JEI's
     * shift-click on its own plus button and lets the handler fill all
     * operations that the current inventory/container can accept.
     */
    public static boolean transfer(
        CraftStep step,
        boolean recursive,
        boolean maxTransfer
    ) {
        missingMessage = null;
        if (!recursive) {
            if (!TransferScreens.exposeParentContainer()) return false;
            TransferBatches.ResolvedPlan plan = TransferBatches.resolve(step);
            return plan != null && plan.chunk() > 0
                && TransferExecutor.runTransfer(plan.layout(), plan.resolvedInputs(), plan.chunk(), maxTransfer);
        }

        var client = Minecraft.getInstance();
        if (!canRunAutomaticCrafting(client)) {
            missingMessage = Component.translatable("advancedjei.chain.server_required");
            return false;
        }
        var menu = client.player.containerMenu;
        if (!AutoCraftRegistry.supportsMenu(menu)) {
            missingMessage = Component.translatable("advancedjei.chain.unsupported_menu");
            return false;
        }
        RecipeTree tree = RecipeTreeSession.craftingTree();
        if (tree == null || step == null || step.total().signum() <= 0 || RecipeTreeSession.rebuilding(tree)) return false;
        if (serverMenu != null && !sameSession(client)) cancelQueue();
        if (queued.size() + preparing.size() >= CraftNetwork.MAX_QUEUE) {
            missingMessage = Component.translatable("advancedjei.chain.queue_full");
            return false;
        }
        if (!TransferScreens.exposeParentContainer() || client.player == null || client.player.containerMenu != menu
                || !clearGrid(menu)) return false;
        serverMenu = menu;
        connection = client.getConnection();
        level = client.level;
        preparing.add(new Preparation(tree, step));
        client.player.displayClientMessage(Component.translatable("advancedjei.chain.preparing"), true);
        return true;
    }

    private static boolean sameSession(Minecraft client) {
        return client.level == level && connection == client.getConnection() && canRunAutomaticCrafting(client)
            && client.player.containerMenu == serverMenu;
    }

    public static void tick() {
        if (serverMenu != null && !sameSession(Minecraft.getInstance())) cancelQueue();
    }

    /** Spend at most one slice on the oldest unsent order. Never reserve a server id for a draft. */
    public static boolean advancePreparation() {
        var task = preparing.peek();
        if (task == null) return false;
        var client = Minecraft.getInstance();
        if (!sameSession(client)) {
            cancelQueue();
            return false;
        }
        missingMessage = null;
        CraftNetwork.Request request = null;
        try {
            if (task.current()) {
                if (!task.advance(System.nanoTime() + 2_000_000L)) return true;
                if (task.encoder != null) request = task.encoder.result();
            }
        } catch (RuntimeException error) {
            com.mojang.logging.LogUtils.getLogger().warn("Could not prepare crafting request", error);
        }
        if (preparing.peek() != task) return true;
        preparing.remove();
        if (request != null && sameSession(client) && task.current() && submitPlan(serverMenu, request)) return true;
        releaseIfIdle();
        showFailure();
        return true;
    }

    private static void releaseIfIdle() {
        if (queued.isEmpty() && preparing.isEmpty()) {
            serverMenu = null;
            connection = null;
            level = null;
        }
    }

    private static boolean hasCraftServer(Minecraft minecraft) {
        var connection = minecraft.getConnection();
        return connection != null && (connection.getConnection().isMemoryConnection()
            || CraftNetwork.CHANNEL.isRemotePresent(connection.getConnection()));
    }

    private static boolean canRunAutomaticCrafting(Minecraft minecraft) {
        return Config.RECIPE_TREE_ENABLED.get()
            && Config.AUTOMATIC_CRAFTING_ENABLED.get()
            && hasCraftServer(minecraft) && CraftTasks.allowsAutomation()
            && DirectoryRecipePlugin.getJeiRuntime() != null
            && minecraft.level != null
            && minecraft.player != null
            && minecraft.gameMode != null;
    }

    private static boolean clearGrid(AbstractContainerMenu menu) {
        if (!menu.getCarried().isEmpty() || AutoCraftRegistry.isOccupied(menu)) {
            missingMessage = Component.translatable("advancedjei.chain.clear_grid");
            return false;
        }
        return true;
    }

    private static boolean submitPlan(AbstractContainerMenu menu, CraftNetwork.Request request) {
        if (!AutoCraftRegistry.supportsMenu(menu)) {
            missingMessage = Component.translatable("advancedjei.chain.unsupported_menu");
            return false;
        }
        if (!clearGrid(menu) || request.menu() != menu.containerId || request.target().signum() <= 0) return false;
        if (queued.size() >= CraftNetwork.MAX_QUEUE) {
            missingMessage = Component.translatable("advancedjei.chain.queue_full");
            return false;
        }
        sequence = request.id();
        queued.add(sequence);
        serverMenu = menu;
        CraftNetwork.CHANNEL.sendToServer(request);
        if (queued.size() > 1) {
            Minecraft.getInstance().player.displayClientMessage(Component.translatable("advancedjei.chain.queued", queued.size()), true);
        }
        return true;
    }

    public static void receive(CraftNetwork.Result result) {
        if (!queued.remove(result.id())) return;
        releaseIfIdle();
        TreeInventory.refreshInventory();
        RecipeTreeFavorites.refreshNow();
        if (result.stop() != CraftStop.DONE) {
            missingMessage = Component.translatable("advancedjei.chain.server_failed", result.produced(),
                Component.translatable(result.stop().key()));
            showFailure();
        }
    }
    private static void showFailure() {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(failureMessage(), true);
    }

    private static void cancelQueue() {
        preparing.clear();
        if (!queued.isEmpty() && connection == Minecraft.getInstance().getConnection()
                && hasCraftServer(Minecraft.getInstance())) {
            for (int id : queued) CraftNetwork.CHANNEL.sendToServer(new CraftNetwork.Cancel(id));
        }
        queued.clear();
        releaseIfIdle();
    }
}
