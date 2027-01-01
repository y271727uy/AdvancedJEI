package com.y271727uy.advancedjei.feature.recipetree.core.util;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import net.minecraft.world.item.ItemStack;

public final class TreeStacks {
    private TreeStacks() {
    }

    public static ItemStack copyStack(ItemStack stack) {
        return FluidRecipeIntegration.copyWithDisplay(stack);
    }

    public static java.util.List<ItemStack> copies(java.util.List<ItemStack> items) {
        return items.stream().map(TreeStacks::copyStack).toList();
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

    public static PlannerAmount mapAmount(ItemStack stack, PlannerAmount units) {
        if (stack == null || stack.isEmpty() || units.signum() <= 0) {
            return PlannerAmount.ZERO;
        }
        return FluidRecipeIntegration.treeFluid(stack).isPresent()
            ? FluidRecipeIntegration.amountForUnits(stack, units) : units;
    }

    public static long requiredMapAmount(ItemStack stack) {
        return mapAmount(stack, Math.max(1L, stack == null ? 1L : stack.getCount()));
    }
}
