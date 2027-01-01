package com.y271727uy.advancedjei.feature.recipetree.transfer;

import com.y271727uy.advancedjei.feature.recipetree.core.model.CraftStep;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.CandidateSupply;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.List;

final class TransferBatches {
    record ResolvedPlan(IRecipeLayoutDrawable<?> layout, List<String> resolvedInputs, int chunk) {
    }

    private TransferBatches() {}

    static ResolvedPlan resolve(CraftStep step) {
        if (step == null || step.batches().signum() < 1) return null;
        return RecipeLookup.createLayout(step.recipe()).map(layout -> {
            var keys = new ArrayList<String>();
            var configured = step.selectedInputs();
            int bound = Integer.MAX_VALUE;
            for (var view : layout.getRecipeSlotsView().getSlotViews()) {
                if (view.getRole() != RecipeIngredientRole.INPUT) continue;
                var options = RecipeLookup.candidateStacks(view);
                int index = keys.size();
                String key = index < configured.size() ? configured.get(index) : "";
                if (key.isEmpty()) {
                    key = CandidateSupply.findCandidateWithSupply(options, false)
                        .map(IngredientKeys::ingredientKey).orElse("");
                }
                keys.add(key);
                bound = Math.min(bound, capacity(options, key));
            }
            int limit = bound == Integer.MAX_VALUE ? 1 : bound;
            int count = (int) Math.min(step.batches().longValueSaturated(), limit);
            return new ResolvedPlan(layout, List.copyOf(keys), count);
        }).orElse(null);
    }

    private static int capacity(List<ItemStack> options, String key) {
        return options.stream()
            .filter(item -> key.isEmpty() || key.equals(IngredientKeys.ingredientKey(item)))
            .mapToInt(item -> Math.max(1, item.getMaxStackSize() / Math.max(item.getCount(), 1)))
            .max().orElse(Integer.MAX_VALUE);
    }
}
