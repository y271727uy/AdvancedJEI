package com.y271727uy.advancedjei.feature.recipetree.core.model;

import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import net.minecraft.world.item.ItemStack;
import java.util.List;

public record RecipeInput(List<ItemStack> alternatives, List<Integer> slotIndexes) {
    public RecipeInput {
        var items = new java.util.ArrayList<ItemStack>(alternatives.size());
        for (var item : alternatives) {
            if (item != null && !item.isEmpty()) items.add(TreeStacks.copyStack(item));
        }
        alternatives = List.copyOf(items);
        slotIndexes = List.copyOf(slotIndexes);
    }

    public ItemStack first() {
        if (alternatives.isEmpty()) return ItemStack.EMPTY;
        return TreeStacks.copyStack(alternatives.get(0));
    }
}
