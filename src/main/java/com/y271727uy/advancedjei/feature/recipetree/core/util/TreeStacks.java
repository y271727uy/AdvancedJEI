package com.y271727uy.advancedjei.feature.recipetree.core.util;

import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import net.minecraft.world.item.ItemStack;

public final class TreeStacks {
    private TreeStacks() {
    }

    public static ItemStack copyStack(ItemStack stack) {
        ItemStack copy = FluidRecipeIntegration.copyWithDisplay(stack);
        return copy == null ? ItemStack.EMPTY : copy;
    }

    public static ItemStack copyWithCount(ItemStack source, long count) {
        ItemStack copy = copyStack(source);
        copy.setCount((int) Math.min(Integer.MAX_VALUE, Math.max(1L, count)));
        return copy;
    }

    public static long mapAmount(ItemStack stack, long units) {
        if (stack == null || stack.isEmpty() || units <= 0) {
            return 0L;
        }
        if (FluidRecipeIntegration.treeFluid(stack).isPresent()) {
            return FluidRecipeIntegration.amountForUnits(stack, units);
        }
        return units;
    }

    public static long requiredMapAmount(ItemStack stack) {
        return mapAmount(stack, Math.max(1L, stack == null ? 1L : stack.getCount()));
    }
}
