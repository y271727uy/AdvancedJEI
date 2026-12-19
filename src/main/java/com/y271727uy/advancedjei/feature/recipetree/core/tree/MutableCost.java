package com.y271727uy.advancedjei.feature.recipetree.core.tree;

import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import net.minecraft.world.item.ItemStack;
import java.util.List;

public final class MutableCost {
    public final ItemStack stack;
    public final List<ItemStack> alternatives;
    public long amount;

    public MutableCost(ItemStack stack, long amount) {
        this(stack, List.of(stack), amount);
    }

    public MutableCost(ItemStack stack, List<ItemStack> alternatives, long amount) {
        this.stack = TreeStacks.copyStack(stack);
        this.stack.setCount(1);
        this.alternatives = alternatives.stream()
            .map(alternative -> {
                ItemStack copy = TreeStacks.copyStack(alternative);
                copy.setCount(1);
                return copy;
            })
            .toList();
        this.amount = amount;
    }
}
