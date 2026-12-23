package com.y271727uy.advancedjei.feature.recipetree.core.model;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import net.minecraft.world.item.ItemStack;
import java.util.List;

public record CraftStep(
    RecipeRef recipe,
    ItemStack stack,
    List<ItemStack> alternatives,
    List<String> selectedInputs,
    PlannerAmount batches,
    PlannerAmount remaining,
    PlannerAmount total,
    Progress progress,
    List<String> nodePaths
) {
    public CraftStep {
        stack = TreeStacks.copyStack(stack);
        alternatives = alternatives.stream().map(TreeStacks::copyStack).toList();
        selectedInputs = List.copyOf(selectedInputs);
        nodePaths = List.copyOf(nodePaths);
    }
}
