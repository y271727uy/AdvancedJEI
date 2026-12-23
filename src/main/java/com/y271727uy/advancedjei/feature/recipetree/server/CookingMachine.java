package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.mixin.crafting.FurnaceMenuAccessor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;

// Timed machines run their own processing, fuel consumption and XP logic.
final class CookingMachine {
    private int waiting;

    static boolean supports(AbstractContainerMenu menu, AbstractCookingRecipe recipe) {
        return menu instanceof AbstractFurnaceMenu && menu instanceof FurnaceMenuAccessor furnace
            && furnace.advancedjei$getRecipeType() == recipe.getType()
            && menu.slots.size() >= 3 && menu.getSlot(2) instanceof FurnaceResultSlot
            && menu.getSlot(0).container == menu.getSlot(2).container
            && recipe.getIngredients().size() == 1;
    }

    // Negative: a CraftStop. 0 pending, positive actual output.
    int tick(ServerPlayer player, AbstractContainerMenu menu, CraftPlanner.Operation op) {
        if (!(op.recipe() instanceof AbstractCookingRecipe recipe) || !supports(menu, recipe)) return CraftStop.UNSUPPORTED.code();
        Slot input = menu.getSlot(0);
        Slot result = menu.getSlot(2);
        ItemStack wanted = op.inputs().get(0);
        if (!input.isActive() || !result.isActive()) return CraftStop.UNSUPPORTED.code();
        if (waiting == 0) {
            if (input.hasItem() || result.hasItem()) return CraftStop.OCCUPIED.code();
            if (!input.mayPlace(wanted)) return CraftStop.UNSUPPORTED.code();
            var level = player.serverLevel();
            var probe = new SimpleContainer(wanted.copy());
            if (level.getRecipeManager().getRecipeFor(
                ((FurnaceMenuAccessor) menu).advancedjei$getRecipeType(), probe, level)
                .filter(match -> match.getId().equals(recipe.getId())).isEmpty()) return CraftStop.RECIPE_MISMATCH.code();
            if (!ServerInventory.fits(player, op.output())) return CraftStop.NO_SPACE.code();
            if (!ServerInventory.insertOne(player, input, wanted)) return CraftStop.INVENTORY_CHANGED.code();
            waiting = 1;
            return 0;
        }
        if (++waiting > Math.max(1200, Math.min(12000L, 4L * recipe.getCookingTime()))) return CraftStop.MACHINE_TIMEOUT.code();
        if (!result.hasItem()) return ItemStack.matches(input.getItem(), wanted) ? 0 : CraftStop.OCCUPIED.code();
        if (input.hasItem() || !ItemStack.matches(result.getItem(), op.output())) return CraftStop.OCCUPIED.code();
        waiting = 0;
        return VanillaCraft.take(player, menu, result, op.output());
    }
}
