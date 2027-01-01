package com.y271727uy.advancedjei.feature.recipetree.core.supply;

import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import net.minecraft.world.item.ItemStack;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeRef;
import java.util.List;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

public final class CandidateSearchBudget {
    // Shared across the expansion, independent of the exact inventory search.
    int graphNodes = 128;
    int graphOptions = 4096;
    int remaining = CandidateSupply.MAX_CANDIDATE_SEARCH_VISITS;

    private long deadline = Long.MAX_VALUE;
    private SupplyGraph<RecipeSnapshot, ItemStack> pending;

    private int nodeFloor;
    private RecipeLookup.Query query;
    private CandidateSupply.RecipeScan scan;
    private String scanning;
    private Map<String, List<RecipeSnapshot>> cache;
    private SupplyGraph<RecipeSnapshot, ItemStack> ready;
    private Map<String, Long> memoryStock;
    private final Map<Set<String>, SupplyGraph.Memory<RecipeSnapshot, ItemStack>> memories = new java.util.HashMap<>();
    private int checkpoint;

    // Adapter callbacks must return a complete list. Yield before emitting any edge for this
    // producer. Computatio leaves that node at the front of its queue if the source throws.
    public static final class Waiting extends RuntimeException {
        private Waiting() { super(null, null, false, false); }
    }

    public List<RecipeRef> candidates(ItemStack item) {
        var next = new RecipeLookup.Query(item);
        var choices = next.advance(deadline);
        if (choices != null) return choices;
        query = next;
        throw new Waiting();
    }

    List<RecipeSnapshot> load(ItemStack item, String id, Map<String, List<RecipeSnapshot>> recipes) {
        var known = recipes.get(id);
        if (known != null) return known;
        scan = new CandidateSupply.RecipeScan(id, candidates(item));
        scanning = id;
        cache = recipes;
        if (!finishScan()) throw new Waiting();
        return recipes.get(id);
    }

    private boolean finishScan() {
        var result = scan.advance(deadline);
        if (result == null) return false;
        cache.put(scanning, result);
        scan = null;
        cache = null;
        return true;
    }

    public void checkpoint() {
        checkpoint = remaining;
    }

    public void retry() {
        remaining = checkpoint;
    }

    public void selected() {
        ready = null;
        checkpoint();
    }

    public boolean beginFrame(long deadline) {
        this.deadline = deadline;
        checkpoint();
        if (query != null && query.advance(deadline) == null) return false;
        query = null;
        if (scan != null && !finishScan()) return false;
        nodeFloor = 0;
        // Resume before retrying the input selection, even if JEI lookup alone took a full frame.
        return pending == null || pending.advance(deadline, graphNodes - nodeFloor);
    }

    public boolean waiting() {
        return pending != null;
    }

    SupplyGraph<RecipeSnapshot, ItemStack> explore(Collection<ItemStack> targets,
        SupplySearch.Adapter<RecipeSnapshot, ItemStack> recipes, Map<String, Long> stock,
        Set<String> bookmarks, boolean rank) {
        if (ready != null) return ready;
        if (pending == null) {
            if (memoryStock != stock) {
                memoryStock = stock;
                memories.clear();
            }
            var memory = memories.computeIfAbsent(bookmarks, ignored -> new SupplyGraph.Memory<>());
            pending = new SupplyGraph<>(targets, recipes, stock, bookmarks, this, rank, true, memory);
        }
        if (!pending.advance(deadline, graphNodes - nodeFloor)) return null;
        ready = pending;
        pending = null;
        return ready;
    }

    public boolean visit() {
        if (remaining <= 0) {
            return false;
        }
        remaining--;
        return true;
    }

    boolean exhausted() {
        return remaining <= 0;
    }
}
