package com.y271727uy.advancedjei.feature.recipetree.transfer;

import com.y271727uy.advancedjei.feature.recipetree.server.CraftStop;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.advancedjei.feature.recipetree.core.model.CraftStep;
import com.y271727uy.advancedjei.feature.recipetree.server.CraftNetwork;
import com.y271727uy.advancedjei.feature.recipetree.server.CraftTasks;
import com.y271727uy.advancedjei.feature.recipetree.server.CraftStation;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.TreeInventory;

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
        var station = CraftStation.find(menu);
        if (station == null && !(menu instanceof AbstractFurnaceMenu)) {
            missingMessage = Component.translatable("advancedjei.chain.unsupported_menu");
            return false;
        }
        RecipeTree tree = RecipeTreeSession.craftingTree();
        RecipeTree order = tree == null ? null : tree.requestFor(step);
        if (order == null || !TransferScreens.exposeParentContainer() || client.player.containerMenu != menu) {
            return false;
        }
        return submitPlan(menu, station, order, step.total());
    }

    public static void tick() {
        var client = Minecraft.getInstance();
        if (serverMenu != null && (!canRunAutomaticCrafting(client) || client.player.containerMenu != serverMenu)) {
            cancelQueue();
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

    private static boolean submitPlan(AbstractContainerMenu menu, CraftStation station, RecipeTree order, PlannerAmount requested) {
        if (!menu.getCarried().isEmpty() || (station != null && !station.grid().isEmpty())) {
            missingMessage = Component.translatable("advancedjei.chain.clear_grid");
            return false;
        }
        if (requested.signum() <= 0) return false;
        if (serverMenu != null && serverMenu != menu) cancelQueue();
        if (queued.size() >= CraftNetwork.MAX_QUEUE) {
            missingMessage = Component.translatable("advancedjei.chain.queue_full");
            return false;
        }
        var nodes = CraftHints.collect(order);
        if (nodes.isEmpty()) return false;
        if (++sequence == 0) sequence++;
        var request = new CraftNetwork.Request(sequence, menu.containerId, TreeAmounts.order(requested), nodes);
        if (!request.fitsPacket()) return false;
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
        if (queued.isEmpty()) serverMenu = null;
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
        if (!queued.isEmpty() && hasCraftServer(Minecraft.getInstance())) {
            for (int id : queued) CraftNetwork.CHANNEL.sendToServer(new CraftNetwork.Cancel(id));
        }
        queued.clear();
        serverMenu = null;
    }
}
