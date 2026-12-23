package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.feature.recipetree.core.util.ToolWear;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import net.minecraftforge.event.ForgeEventFactory;
import java.util.ArrayList;

final class VanillaCraft {
    static int batchSize(ServerPlayer player, AbstractContainerMenu menu, CraftPlanner planner) {
        var first = planner.operations.getFirst();
        if (!first.batchable() || first.inputs().isEmpty() || !ordinary(menu, planner.station)) return 1;

        int limit = first.times() > 1 ? (int) Math.min(CraftBatch.MAX_SIZE, first.times()) : CraftBatch.MAX_SIZE;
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
        if (first.times() > 1) return Math.max(1, Math.min(limit, space / first.output().getCount()));
        // Leave room for the next product. In a tight inventory keep the original
        // order, which lets the consumer free up space before making more inputs.
        int spare = first.output().getMaxStackSize();
        if (space < 2 * spare || player.getInventory().getFreeSlot() < 0) {
            return CraftBatch.size(planner.operations, first::sameBatch, limit, space, first.output().getCount());
        }
        return CraftBatch.group(planner.operations, first::sameBatch, first::canCross,
            limit, space - spare, first.output().getCount());
    }

    // Other menus may do more than hand out the result.
    static boolean ordinary(AbstractContainerMenu menu, CraftStation station) {
        return (menu.getClass() == CraftingMenu.class || menu.getClass() == InventoryMenu.class)
            && station.result().getClass() == ResultSlot.class;
    }

    /** How many of a combined operation can be done at once with the space there is. */
    static int combinedSize(ServerPlayer player, CraftPlanner.Operation op) {
        return (int) Math.max(1, Math.min(op.times(), ServerInventory.capacity(player, op.output()) / op.output().getCount()));
    }

    /**
     * Makes one item in the real grid, so that the recipe and every restriction on it are checked as usual. The
     * others are the same, so their materials and products are only exchanged. Statistics count every item, but
     * the crafting event is only fired once for all of them. Tools may limit the number to less than {@code count}.
     */
    static int craftCombined(ServerPlayer player, AbstractContainerMenu menu, CraftStation station,
                             CraftPlanner.Operation op, int count) {
        // Use up the most worn tools first. Those about to break only do a single craft, in the real grid.
        var wears = new ArrayList<ToolWear>();
        if (op.tools() != 0) {
            var inputs = new ArrayList<>(op.inputs());
            for (int i = 0; i < inputs.size(); i++) if (op.tool(i)) {
                ItemStack tool = ServerInventory.tool(player, inputs.get(i), false);
                var wear = tool == null ? null : ToolWear.of(tool);
                if (wear == null) return CraftStop.INVENTORY_CHANGED.code();
                inputs.set(i, tool);
                wears.add(wear);
                count = (int) Math.max(1, Math.min(count, wear.safeUses(tool)));
            }
            op = new CraftPlanner.Operation(op.recipe(), inputs, op.output(), op.target(), false, true, op.tools(), op.times());
        }
        var needed = new ArrayList<ItemStack>();
        var amounts = new ArrayList<Integer>();
        for (int i = 0; i < op.inputs().size(); i++) {
            if (op.tool(i)) continue;
            ItemStack input = op.inputs().get(i);
            int known = 0;
            while (known < needed.size() && !ItemStack.isSameItemSameTags(needed.get(known), input)) known++;
            if (known == needed.size()) {
                needed.add(input);
                amounts.add(0);
            }
            amounts.set(known, amounts.get(known) + 1);
        }
        for (int i = 0; i < needed.size(); i++) {
            if (ServerInventory.count(player, needed.get(i)) / amounts.get(i) < count) return CraftStop.INVENTORY_CHANGED.code();
        }
        var used = new ArrayList<ItemStack>();
        int made = craft(player, menu, station, op, 1, used);
        if (made != op.output().getCount() || count == 1) return made;
        // A tool that wore differently than foretold: only the real craft counts.
        var left = new ArrayList<ItemStack>();
        for (int i = 0, tool = 0; i < op.inputs().size(); i++) if (op.tool(i)) {
            ItemStack before = op.inputs().get(i);
            ItemStack after = used.get(i);
            int damage = wears.get(tool++).damage();
            if (!ToolWear.same(before, after) || !ToolWear.settled(after)) return made;
            int worn = after.getDamageValue() - before.getDamageValue();
            // Tools may be spared in creative mode.
            if (worn != damage && (worn != 0 || !player.getAbilities().instabuild)) return made;
            left.add(worn == 0 ? after.copy() : ToolWear.worn(after, before.getDamageValue() + Math.toIntExact((long) damage * count)));
        }

        int others = count - 1;
        for (int i = 0; i < needed.size(); i++) {
            long amount = (long) others * amounts.get(i);
            if (ServerInventory.remove(player, needed.get(i), amount) != amount) return CraftStop.INVENTORY_CHANGED.code();
        }
        for (int i = 0, tool = 0; i < op.inputs().size(); i++) if (op.tool(i)) {
            if (ServerInventory.remove(player, used.get(i), 1) != 1) return CraftStop.INVENTORY_CHANGED.code();
            player.getInventory().placeItemBackInInventory(left.get(tool++));
        }
        var grid = NonNullList.withSize(station.grid().getContainerSize(), ItemStack.EMPTY);
        int width = op.recipe() instanceof ShapedRecipe shaped ? shaped.getWidth() : station.grid().getWidth();
        var ingredients = op.recipe().getIngredients();
        for (int i = 0, choice = 0; i < ingredients.size(); i++) {
            if (!ingredients.get(i).isEmpty()) grid.set(i / width * station.grid().getWidth() + i % width, op.inputs().get(choice++).copy());
        }
        ItemStack output = op.output().copyWithCount(others * made);
        output.onCraftedBy(player.level(), player, output.getCount());
        ForgeEventFactory.firePlayerCraftingEvent(player, output,
            new TransientCraftingContainer(menu, station.grid().getWidth(), station.grid().getHeight(), grid));
        player.getInventory().placeItemBackInInventory(output);
        player.getInventory().setChanged();
        return count * made;
    }

    static int craft(ServerPlayer player, AbstractContainerMenu menu, CraftStation station,
                     CraftPlanner.Operation op, int count) {
        return craft(player, menu, station, op, count, new ArrayList<>());
    }

    // Reports for each input what is left of it in the grid.
    private static int craft(ServerPlayer player, AbstractContainerMenu menu, CraftStation station,
                             CraftPlanner.Operation op, int count, ArrayList<ItemStack> leftovers) {
        var grid = station.grid();
        if (!(op.recipe() instanceof CraftingRecipe recipe)) return CraftStop.UNSUPPORTED.code();
        if (!grid.isEmpty() || station.result().hasItem() || !station.result().isActive()) return CraftStop.OCCUPIED.code();
        var level = player.serverLevel();
        var inventory = player.getInventory();
        int width = recipe instanceof ShapedRecipe shaped ? shaped.getWidth() : grid.getWidth();
        int choice = 0;
        var inputs = new ArrayList<ItemStack>();
        var slots = new ArrayList<Slot>();
        try {
            for (int i = 0; i < recipe.getIngredients().size(); i++) {
                var ingredient = recipe.getIngredients().get(i);
                if (ingredient.isEmpty()) continue;
                ItemStack wanted = op.inputs().get(choice++);
                int dest = i / width * grid.getWidth() + i % width;
                Slot target = station.inputs().get(dest);
                if (!BulkCraft.consumed(wanted) && ServerInventory.count(player, wanted) == 0) {
                    // An earlier craft may have noted something on the tool, or spared it in creative mode.
                    ItemStack tool = ServerInventory.tool(player, wanted, !player.getAbilities().instabuild);
                    if (tool != null) wanted = tool;
                }
                inputs.add(wanted);
                slots.add(target);
                if (!target.mayPickup(player) || !ingredient.test(wanted)) return CraftStop.RECIPE_MISMATCH.code();
                if (!ServerInventory.insert(player, target, wanted, count)) return CraftStop.INVENTORY_CHANGED.code();
            }
            if (!recipe.matches(grid, level)) return CraftStop.RECIPE_MISMATCH.code();
            boolean verified = false;
            if (station.result().container instanceof ResultContainer results) {
                Recipe<?> used = results.getRecipeUsed();
                if (used != null) {
                    if (!used.getId().equals(recipe.getId())) return CraftStop.RECIPE_MISMATCH.code();
                    verified = true;
                }
            }
            if (!verified && level.getRecipeManager().getRecipeFor(RecipeType.CRAFTING, grid, level)
                .filter(match -> match.getId().equals(recipe.getId())).isEmpty()) return CraftStop.RECIPE_MISMATCH.code();
            if (count == 1) {
                int made = take(player, menu, station.result(), op.output());
                for (int i = 0; i < inputs.size(); i++) {
                    ItemStack left = slots.get(i).getItem().copy();
                    leftovers.add(left);
                    if (made > 0 && !BulkCraft.consumed(inputs.get(i))) ToolWear.observe(inputs.get(i), left, level.getGameTime());
                }
                return made;
            }

            Slot result = station.result();
            int total = count * op.output().getCount();
            if (!result.mayPickup(player) || !ItemStack.matches(result.getItem(), op.output())
                || hasRemainingItems(recipe, grid)) return CraftStop.RECIPE_MISMATCH.code();
            if (!menu.getCarried().isEmpty()) return CraftStop.CURSOR.code();
            if (ServerInventory.capacity(player, op.output()) < total) return CraftStop.NO_SPACE.code();
            // Vanilla handles each result's onTake, recipe awards and crafting events.
            // Never retry a partial shift-click: some output may already be in the inventory.
            menu.clicked(result.index, 0, ClickType.QUICK_MOVE, player);
            return grid.isEmpty() && !result.hasItem() && menu.getCarried().isEmpty() ? total : CraftStop.RECIPE_MISMATCH.code();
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
        if (!menu.getCarried().isEmpty()) return CraftStop.CURSOR.code();
        if (!result.mayPickup(player) || !ItemStack.matches(result.getItem(), expected)) return CraftStop.RECIPE_MISMATCH.code();
        if (!ServerInventory.fits(player, expected)) return CraftStop.NO_SPACE.code();
        menu.clicked(result.index, 0, ClickType.PICKUP, player);
        ItemStack taken = menu.getCarried();
        int count = ItemStack.matches(taken, expected) ? taken.getCount() : CraftStop.RECIPE_MISMATCH.code();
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
