package com.y271727uy.advancedjei.feature.recipetree.core.model;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import net.minecraft.world.item.ItemStack;
import java.util.List;

public record Cost(ItemStack stack, List<ItemStack> alternatives, PlannerAmount required, long supplied, PlannerAmount missing) {
    public Cost {
        stack = TreeStacks.copyStack(stack);
        alternatives = alternatives.stream().map(TreeStacks::copyStack).toList();
    }
}
