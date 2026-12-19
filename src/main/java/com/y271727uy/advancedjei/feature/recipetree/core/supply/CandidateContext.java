package com.y271727uy.advancedjei.feature.recipetree.core.supply;

import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import java.util.List;
import java.util.Map;

public final class CandidateContext {
    public final Map<String, Long> available;
    public final Map<String, List<RecipeSnapshot>> recipeCache;

    CandidateContext(Map<String, Long> available, Map<String, List<RecipeSnapshot>> recipeCache) {
        this.available = available;
        this.recipeCache = recipeCache;
    }

    public List<RecipeSnapshot> stockCandidates(String key, List<RecipeSnapshot> recipes, Map<String, Long> stock) {
        return CandidateSupply.stockCandidates(key, recipes, stock, null);
    }

    public List<RecipeSnapshot> stockCandidates(
        String key,
        List<RecipeSnapshot> recipes,
        Map<String, Long> stock,
        String excludedKey
    ) {
        return CandidateSupply.stockCandidates(key, recipes, stock, excludedKey);
    }
}
