package com.y271727uy.advancedjei.feature.recipetree.server;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;

final class VanillaCraft {
    static int batchSize(ServerPlayer player, AbstractContainerMenu menu, CraftPlanner planner) {
        var first = planner.operations.getFirst();
        if (!first.batchable() || first.inputs().isEmpty()
            || (menu.getClass() != CraftingMenu.class && menu.getClass() != InventoryMenu.class)
            || planner.station.result().getClass() != ResultSlot.class) return 1;

        int limit = CraftBatch.MAX_SIZE;
        var grid = planner.station.grid();
        var ingredients = first.recipe().getIngredients();
        int width = first.recipe() instanceof ShapedRecipe shaped ? shaped.getWidth() : grid.getWidth();
        int choice = 0;
        for (int i = 0; i < ingredients.size() && limit > 1; i++) {
            if (ingredients.get(i).isEmpty()) continue;
            ItemStack input = first.inputs().get(choice++);
            int dest = i / width * grid.getWidth() + i % width;
            limit = Math.min(limit, planner.station.inputs().get(dest).getMaxStackSize(input));
            if (input.isDamageableItem() || ItemStack.isSameItemSameTags(input, first.output())) return 1;
        }
        int space = ServerInventory.capacity(player, first.output());
        // Leave room for the next product. In a tight inventory keep the original
        // order, which lets the consumer free up space before making more inputs.
        int spare = first.output().getMaxStackSize();
        if (space < 2 * spare || player.getInventory().getFreeSlot() < 0) {
            return CraftBatch.size(planner.operations, first::sameBatch, limit, space, first.output().getCount());
        }
        return CraftBatch.group(planner.operations, first::sameBatch, first::canCross,
            limit, space - spare, first.output().getCount());
    }

    static int craft(ServerPlayer player, AbstractContainerMenu menu, CraftStation station,
                     CraftPlanner.Operation op, int count) {
        var grid = station.grid();
        if (!grid.isEmpty() || station.result().hasItem() || !station.result().isActive()
            || !(op.recipe() instanceof CraftingRecipe recipe)) return -1;
        var level = player.serverLevel();
        var inventory = player.getInventory();
        int width = recipe instanceof ShapedRecipe shaped ? shaped.getWidth() : grid.getWidth();
        int choice = 0;
        try {
            for (int i = 0; i < recipe.getIngredients().size(); i++) {
                var ingredient = recipe.getIngredients().get(i);
                if (ingredient.isEmpty()) continue;
                ItemStack wanted = op.inputs().get(choice++);
                int dest = i / width * grid.getWidth() + i % width;
                Slot target = station.inputs().get(dest);
                if (!target.mayPickup(player) || !ingredient.test(wanted)
                    || !ServerInventory.insert(player, target, wanted, count)) return -1;
            }
            if (!recipe.matches(grid, level)) return -1;
            boolean verified = false;
            if (station.result().container instanceof ResultContainer results) {
                Recipe<?> used = results.getRecipeUsed();
                if (used != null) {
                    if (!used.getId().equals(recipe.getId())) return -1;
                    verified = true;
                }
            }
            if (!verified && level.getRecipeManager().getRecipeFor(RecipeType.CRAFTING, grid, level)
                .filter(match -> match.getId().equals(recipe.getId())).isEmpty()) return -1;
            if (count == 1) return take(player, menu, station.result(), op.output());

            Slot result = station.result();
            int total = count * op.output().getCount();
            if (!result.mayPickup(player) || !ItemStack.matches(result.getItem(), op.output())
                || !menu.getCarried().isEmpty() || ServerInventory.capacity(player, op.output()) < total
                || hasRemainingItems(recipe, grid)) return -1;
            // Vanilla handles each result's onTake, recipe awards and crafting events.
            // Never retry a partial shift-click: some output may already be in the inventory.
            menu.clicked(result.index, 0, ClickType.QUICK_MOVE, player);
            return grid.isEmpty() && !result.hasItem() && menu.getCarried().isEmpty() ? total : -1;
        } finally {
            for (Slot slot : station.inputs()) {
                if (slot.hasItem() && slot.mayPickup(player)) {
                    ItemStack stack = slot.safeTake(slot.getItem().getCount(), Integer.MAX_VALUE, player);
                    if (!stack.isEmpty()) inventory.placeItemBackInInventory(stack);
                }
            }
            inventory.setChanged();
        }
    }

    static int take(ServerPlayer player, AbstractContainerMenu menu, Slot result, ItemStack expected) {
        if (!result.mayPickup(player) || !ItemStack.matches(result.getItem(), expected)
            || !menu.getCarried().isEmpty()) return -1;
        if (!ServerInventory.fits(player, expected)) return -1;
        menu.clicked(result.index, 0, ClickType.PICKUP, player);
        ItemStack taken = menu.getCarried();
        int count = ItemStack.matches(taken, expected) ? taken.getCount() : -1;
        menu.setCarried(ItemStack.EMPTY);
        if (!taken.isEmpty()) player.getInventory().placeItemBackInInventory(taken);
        return count;
    }

    private static boolean hasRemainingItems(CraftingRecipe recipe, CraftingContainer grid) {
        for (ItemStack item : recipe.getRemainingItems(grid)) {
            if (!item.isEmpty()) return true;
        }
        return false;
    }
}
