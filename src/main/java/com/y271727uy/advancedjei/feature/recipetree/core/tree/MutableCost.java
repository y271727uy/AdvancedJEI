package com.y271727uy.advancedjei.feature.recipetree.core.tree;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import net.minecraft.world.item.ItemStack;
import java.util.List;

public final class MutableCost {
    public final ItemStack stack;
    public final List<ItemStack> alternatives;
    public PlannerAmount amount;

    public MutableCost(ItemStack stack, PlannerAmount amount) {
        this(stack, List.of(stack), amount);
    }

    public MutableCost(ItemStack stack, List<ItemStack> alternatives, PlannerAmount amount) {
        this.stack = unit(stack);
        this.alternatives = alternatives.stream().map(MutableCost::unit).toList();
        this.amount = amount;
    }

    private static ItemStack unit(ItemStack item) {
        return TreeStacks.copyWithCount(item, 1);
    }
}
