package com.y271727uy.advancedjei.feature.recipetree.transfer;

import com.y271727uy.advancedjei.feature.recipetree.core.model.CraftStep;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.CandidateSupply;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.List;

final class TransferBatches {
    record ResolvedPlan(IRecipeLayoutDrawable<?> layout, List<String> resolvedInputs, int chunk) {
    }

    private TransferBatches() {
    }

    static ResolvedPlan resolve(CraftStep step) {
        long requested = step == null ? 0 : step.batches().longValueSaturated();
        if (step == null || requested <= 0) {
            return null;
        }
        IRecipeLayoutDrawable<?> layout = RecipeLookup.createLayout(step.recipe()).orElse(null);
        if (layout == null) {
            return null;
        }
        List<String> resolvedInputs = new ArrayList<>();
        int capacity = resolveInputsAndCapacity(
            layout.getRecipeSlotsView(),
            step.selectedInputs(),
            resolvedInputs
        );
        int chunk = (int) Math.max(1, Math.min(Math.min(Integer.MAX_VALUE, requested), capacity));
        return new ResolvedPlan(layout, List.copyOf(resolvedInputs), chunk);
    }

    private static int resolveInputsAndCapacity(
        IRecipeSlotsView slots,
        List<String> selectedInputs,
        List<String> resolvedOut
    ) {
        int result = Integer.MAX_VALUE;
        int inputIndex = 0;
        boolean foundItemInput = false;
        for (IRecipeSlotView slot : slots.getSlotViews()) {
            if (slot.getRole() != RecipeIngredientRole.INPUT) {
                continue;
            }
            String configured = inputIndex < selectedInputs.size() ? selectedInputs.get(inputIndex) : "";
            inputIndex++;
            List<ItemStack> candidates = RecipeLookup.candidateStacks(slot);
            String selected = !configured.isEmpty()
                ? configured
                : CandidateSupply.findCandidateWithSupply(candidates, false)
                    .map(IngredientKeys::ingredientKey)
                    .orElse("");
            resolvedOut.add(selected);
            int slotCapacity = Integer.MAX_VALUE;
            int bestCapacity = -1;
            for (ItemStack stack : candidates) {
                if (selected.isEmpty() || IngredientKeys.ingredientKey(stack).equals(selected)) {
                    int cap = Math.max(1, stack.getMaxStackSize() / Math.max(1, stack.getCount()));
                    if (cap > bestCapacity) {
                        bestCapacity = cap;
                    }
                }
            }
            if (bestCapacity > 0) {
                slotCapacity = bestCapacity;
            }
            if (slotCapacity != Integer.MAX_VALUE) {
                foundItemInput = true;
                result = Math.min(result, slotCapacity);
            }
        }
        return foundItemInput ? Math.max(1, result) : 1;
    }
}
