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

    // A storage network may change unrelated items every tick. Only recheck keys that
    // influenced this expansion, including absent keys read by the exact inventory ledger.
    private static final class ObservedStock extends java.util.AbstractMap<String, Long> {
        final Map<String, Long> snapshot;
        final Set<String> reads = new java.util.HashSet<>();

        ObservedStock(Map<String, Long> snapshot) {
            this.snapshot = snapshot;
        }

        @Override public Long get(Object key) {
            if (key instanceof String id) reads.add(id);
            return snapshot.get(key);
        }

        @Override public boolean containsKey(Object key) {
            if (key instanceof String id) reads.add(id);
            return snapshot.containsKey(key);
        }

        @Override public Set<Entry<String, Long>> entrySet() {
            return snapshot.entrySet();
        }
    }

    public CandidateContext forExpansion() {
        return new CandidateContext(new ObservedStock(available), recipeCache);
    }

    public boolean stockChanged() {
        if (!(available instanceof ObservedStock observed)) return false;
        var current = TreeInventory.playerInventoryAmounts();
        if (current == observed.snapshot) return false;
        for (String id : observed.reads) {
            if (!java.util.Objects.equals(current.get(id), observed.snapshot.get(id))) return true;
        }
        return false;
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
