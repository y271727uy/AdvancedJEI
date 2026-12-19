package com.y271727uy.advancedjei.feature.recipetree.core.model;

import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import net.minecraft.world.item.ItemStack;
import java.util.List;

public record RecipeInput(List<ItemStack> alternatives, List<Integer> slotIndexes) {
    public RecipeInput {
        alternatives = alternatives.stream()
            .filter(stack -> stack != null && !stack.isEmpty())
            .map(TreeStacks::copyStack)
            .toList();
        slotIndexes = List.copyOf(slotIndexes);
    }

    public ItemStack first() {
        return alternatives.isEmpty() ? ItemStack.EMPTY : TreeStacks.copyStack(alternatives.get(0));
    }
}
