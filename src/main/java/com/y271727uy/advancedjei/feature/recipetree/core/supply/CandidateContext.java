package com.y271727uy.advancedjei.feature.recipetree.core.supply;

import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CandidateContext {
    public final Map<String, Long> available;
    public final Map<String, List<RecipeSnapshot>> recipeCache;
    private final SupplySearch.FailureCache plainFailures = new SupplySearch.FailureCache();
    private SupplySearch.FailureCache bookmarkedFailures;
    private Set<String> cachedBookmarkKeys = Set.of();

    CandidateContext(Map<String, Long> available, Map<String, List<RecipeSnapshot>> recipeCache) {
        this.available = available;
        this.recipeCache = recipeCache;
    }

    SupplySearch.FailureCache failureCache(Set<String> bookmarkedKeys) {
        if (bookmarkedKeys == null || bookmarkedKeys.isEmpty()) {
            return plainFailures;
        }
        if (bookmarkedFailures == null || !cachedBookmarkKeys.equals(bookmarkedKeys)) {
            cachedBookmarkKeys = Set.copyOf(bookmarkedKeys);
            bookmarkedFailures = new SupplySearch.FailureCache();
        }
        return bookmarkedFailures;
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
