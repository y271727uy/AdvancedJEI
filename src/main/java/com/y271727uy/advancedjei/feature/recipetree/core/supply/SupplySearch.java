package com.y271727uy.advancedjei.feature.recipetree.core.supply;

import com.y271727uy.computatio.api.math.SafeMath;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Undo-logged overlay ledger and sound failure-memoized DFS for candidate supply checks.
 *
 * <p>Avoids cloning the full inventory map on every recursive branch (critical when a player
 * is connected to a large storage network) and caches provably monotone failures across
 * candidate/recipe checks within the same inventory snapshot.
 */
public final class SupplySearch {
    private static final int OK = -1;
    private static final int NO_CYCLE = 0xFF;
    private static final int FLAG_BUDGET = 1 << 8;
    private static final int FLAG_DEPTH = 1 << 9;
    private static final int FLAG_GREEDY_STOCK = 1 << 10;
    private static final long ABSENT = Long.MIN_VALUE;

    private SupplySearch() {
    }

    /** Adapter decoupling the search algorithm from Minecraft/JEI types. */
    public interface Adapter<R, I> {
        boolean isEmpty(I item);

        String keyOf(I item);

        List<R> recipesFor(I wanted, String key);

        /** Optional pre-filter used at the final depth when only direct stock can satisfy inputs. */
        default List<R> directStockRecipes(String key, List<R> recipes, Ledger ledger, String excludedKey) {
            return recipes;
        }

        long outputAmountFor(R recipe, String key);

        int inputCount(R recipe);

        List<I> inputAlternatives(R recipe, int inputIndex);

        long requiredAmount(R recipe, I alternative, long crafts);

        /** Credits all outputs produced by {@code crafts} executions of {@code recipe} for {@code key}. */
        void creditOutputs(R recipe, String key, long crafts, Ledger ledger);
    }

    /**
     * Copy-free inventory overlay with O(1) checkpoint and O(touched) rollback.
     * Tracks reads of below-base entries and whether any key currently exceeds base stock.
     */
    public static final class Ledger {
        private final Map<String, Long> base;
        private final Map<String, Long> delta = new HashMap<>(32);
        private String[] trailKeys = new String[64];
        private long[] trailPrev = new long[64];
        private int trailSize;
        private int surplusCount;
        private int consumedReads;

        public Ledger(Map<String, Long> base) {
            this.base = base;
        }

        public long get(String key) {
            long baseVal = base.getOrDefault(key, 0L);
            Long override = delta.get(key);
            if (override != null) {
                long value = override;
                if (value < baseVal) {
                    consumedReads++;
                }
                return value;
            }
            return baseVal;
        }

        public void set(String key, long value) {
            long clamped = Math.max(0L, value);
            long baseVal = base.getOrDefault(key, 0L);
            Long prevBoxed = delta.get(key);
            long curVal = prevBoxed != null ? prevBoxed : baseVal;
            if (curVal == clamped) {
                return;
            }
            if (trailSize == trailKeys.length) {
                int grown = trailKeys.length << 1;
                trailKeys = Arrays.copyOf(trailKeys, grown);
                trailPrev = Arrays.copyOf(trailPrev, grown);
            }
            trailKeys[trailSize] = key;
            trailPrev[trailSize] = prevBoxed != null ? prevBoxed : ABSENT;
            trailSize++;

            boolean wasSurplus = curVal > baseVal;
            boolean nowSurplus = clamped > baseVal;
            if (wasSurplus != nowSurplus) {
                surplusCount += nowSurplus ? 1 : -1;
            }
            if (clamped == baseVal) {
                delta.remove(key);
            } else {
                delta.put(key, clamped);
            }
        }

        public void add(String key, long amount) {
            if (amount <= 0L) {
                return;
            }
            set(key, SafeMath.saturatingAdd(getRaw(key), amount));
        }

        public void consume(String key, long amount) {
            if (amount <= 0L) {
                return;
            }
            set(key, Math.max(0L, getRaw(key) - amount));
        }

        private long getRaw(String key) {
            Long override = delta.get(key);
            return override != null ? override : base.getOrDefault(key, 0L);
        }

        public int checkpoint() {
            return trailSize;
        }

        public void rollback(int mark) {
            while (trailSize > mark) {
                trailSize--;
                String key = trailKeys[trailSize];
                long prev = trailPrev[trailSize];
                trailKeys[trailSize] = null;
                long baseVal = base.getOrDefault(key, 0L);
                long curVal = getRaw(key);
                long restored = prev == ABSENT ? baseVal : prev;
                boolean wasSurplus = curVal > baseVal;
                boolean nowSurplus = restored > baseVal;
                if (wasSurplus != nowSurplus) {
                    surplusCount += nowSurplus ? 1 : -1;
                }
                if (prev == ABSENT || restored == baseVal) {
                    delta.remove(key);
                } else {
                    delta.put(key, restored);
                }
            }
        }

        public boolean hasSurplus() {
            return surplusCount > 0;
        }

        /** Exports current effective values for tests/diagnostics. */
        public Map<String, Long> snapshot() {
            Map<String, Long> copy = new HashMap<>(base);
            for (var entry : delta.entrySet()) {
                if (entry.getValue() <= 0L) {
                    copy.remove(entry.getKey());
                } else {
                    copy.put(entry.getKey(), entry.getValue());
                }
            }
            return copy;
        }
    }

    /**
     * Monotone failure cache scoped to a single immutable base stock snapshot and bookmark set.
     *
     * <p>An entry {@code minFailedByDepth[d] = req} means: at depth {@code d}, with stock
     * {@code <= base} (no surplus), without hitting budget or external ancestors, supplying
     * {@code req} units of this key is provably impossible. Therefore any query with
     * {@code queryDepth >= d && queryReq >= req} and {@code stock <= base} is guaranteed to fail.
     */
    public static final class FailureCache {
        private static final int DEPTH_SLOTS = CandidateSupply.MAX_CANDIDATE_SEARCH_DEPTH + 1;
        private final Map<String, long[]> entries = new HashMap<>();

        void clear() {
            entries.clear();
        }

        /**
         * Returns {@code 0} if not dominated, {@code 1} if dominated at depth 0 (depth-independent),
         * or {@code 2} if dominated only at {@code depth > 0} (depth-dependent).
         */
        int checkDominated(String key, long required, int depth) {
            long[] mins = entries.get(key);
            if (mins == null) {
                return 0;
            }
            if (mins[0] > 0L && required >= mins[0]) {
                return 1;
            }
            int limit = Math.min(depth, DEPTH_SLOTS - 1);
            for (int d = 1; d <= limit; d++) {
                if (mins[d] > 0L && required >= mins[d]) {
                    return 2;
                }
            }
            return 0;
        }

        void record(String key, long required, int effectiveDepth) {
            if (required <= 0L) {
                return;
            }
            int slot = Math.max(0, Math.min(effectiveDepth, DEPTH_SLOTS - 1));
            long[] mins = entries.computeIfAbsent(key, ignored -> new long[DEPTH_SLOTS]);
            if (mins[slot] == 0L || required < mins[slot]) {
                mins[slot] = required;
            }
        }
    }

    public static <R, I> boolean canSupply(
        I wanted,
        String key,
        long required,
        Ledger ledger,
        Set<String> initialAncestors,
        int depth,
        int maxDepth,
        Adapter<R, I> adapter,
        CandidateSearchBudget budget,
        Set<String> bookmarkedKeys,
        FailureCache cache
    ) {
        Map<String, Integer> activeDepth = new HashMap<>(Math.max(16, initialAncestors.size() * 2 + 8));
        for (String ancestor : initialAncestors) {
            activeDepth.put(ancestor, 0);
        }
        int baseActiveDepth = initialAncestors.isEmpty() ? 1 : 2;
        return searchCandidate(
            wanted, key, required, ledger, activeDepth, baseActiveDepth,
            depth, maxDepth, adapter, budget, bookmarkedKeys, cache
        ) == OK;
    }

    public static <R, I> boolean supplyRecipe(
        R recipe,
        String key,
        long missing,
        Ledger ledger,
        Set<String> initialAncestors,
        int depth,
        int maxDepth,
        Adapter<R, I> adapter,
        CandidateSearchBudget budget,
        Set<String> bookmarkedKeys,
        FailureCache cache
    ) {
        Map<String, Integer> activeDepth = new HashMap<>(Math.max(16, initialAncestors.size() * 2 + 8));
        for (String ancestor : initialAncestors) {
            activeDepth.put(ancestor, 0);
        }
        int baseActiveDepth = initialAncestors.isEmpty() ? 1 : 2;
        return searchRecipe(
            recipe, key, missing, ledger, activeDepth, baseActiveDepth,
            depth, maxDepth, adapter, budget, bookmarkedKeys, cache
        ) == OK;
    }

    private static <R, I> int searchCandidate(
        I wanted,
        String key,
        long required,
        Ledger ledger,
        Map<String, Integer> activeDepth,
        int callOrder,
        int depth,
        int maxDepth,
        Adapter<R, I> adapter,
        CandidateSearchBudget budget,
        Set<String> bookmarkedKeys,
        FailureCache cache
    ) {
        if (budget == null || budget.exhausted()) {
            return NO_CYCLE | FLAG_BUDGET;
        }
        if (wanted == null || adapter.isEmpty(wanted)) {
            return OK;
        }
        if (bookmarkedKeys != null && bookmarkedKeys.contains(key)) {
            return OK;
        }
        int beforeConsumedReads = ledger.consumedReads;
        long present = ledger.get(key);
        if (present >= required) {
            ledger.set(key, present - required);
            return OK;
        }
        if (depth >= maxDepth) {
            return NO_CYCLE | FLAG_DEPTH;
        }
        Integer existingCycle = activeDepth.get(key);
        if (existingCycle != null) {
            return Math.min(NO_CYCLE, existingCycle);
        }
        if (cache != null && !ledger.hasSurplus()) {
            int dominated = cache.checkDominated(key, required, depth);
            if (dominated != 0) {
                return dominated == 1 ? NO_CYCLE : (NO_CYCLE | FLAG_DEPTH);
            }
        }
        if (!budget.visit()) {
            return NO_CYCLE | FLAG_BUDGET;
        }

        List<R> recipes = adapter.recipesFor(wanted, key);
        if (recipes.isEmpty()) {
            if (cache != null && ledger.consumedReads == beforeConsumedReads) {
                cache.record(key, required, 0);
            }
            return NO_CYCLE;
        }

        long missing = required - present;
        boolean finalDepth = depth + 1 >= maxDepth;
        boolean useDirectIndex = finalDepth && (bookmarkedKeys == null || bookmarkedKeys.isEmpty());
        List<R> candidateRecipes = useDirectIndex
            ? adapter.directStockRecipes(key, recipes, ledger, key)
            : recipes;
        if (candidateRecipes.isEmpty()) {
            int fail = useDirectIndex && recipes.size() > 0 ? (NO_CYCLE | FLAG_DEPTH) : NO_CYCLE;
            if (cache != null && ledger.consumedReads == beforeConsumedReads) {
                cache.record(key, required, (fail & FLAG_DEPTH) != 0 ? depth : 0);
            }
            return fail;
        }

        activeDepth.put(key, callOrder);
        int mark = ledger.checkpoint();
        ledger.set(key, 0L);

        int combinedFail = useDirectIndex && candidateRecipes.size() < recipes.size()
            ? (NO_CYCLE | FLAG_DEPTH)
            : NO_CYCLE;
        for (R recipe : candidateRecipes) {
            if (!budget.visit()) {
                combinedFail = mergeFail(combinedFail, NO_CYCLE | FLAG_BUDGET);
                break;
            }
            int recipeMark = ledger.checkpoint();
            int res = searchRecipe(
                recipe, key, missing, ledger, activeDepth, callOrder + 1,
                depth, maxDepth, adapter, budget, bookmarkedKeys, cache
            );
            if (res == OK) {
                activeDepth.remove(key);
                return OK;
            }
            ledger.rollback(recipeMark);
            combinedFail = mergeFail(combinedFail, res);
            if ((combinedFail & FLAG_BUDGET) != 0) {
                break;
            }
        }

        ledger.rollback(mark);
        activeDepth.remove(key);

        if (cache != null
            && (combinedFail & (FLAG_BUDGET | FLAG_GREEDY_STOCK)) == 0
            && (combinedFail & NO_CYCLE) >= callOrder
            && ledger.consumedReads == beforeConsumedReads) {
            int effectiveDepth = (combinedFail & FLAG_DEPTH) != 0 ? depth : 0;
            cache.record(key, required, effectiveDepth);
        }
        return combinedFail;
    }

    private static <R, I> int searchRecipe(
        R recipe,
        String key,
        long missing,
        Ledger ledger,
        Map<String, Integer> activeDepth,
        int callOrder,
        int depth,
        int maxDepth,
        Adapter<R, I> adapter,
        CandidateSearchBudget budget,
        Set<String> bookmarkedKeys,
        FailureCache cache
    ) {
        long crafts = SafeMath.ceilDiv(missing, Math.max(1L, adapter.outputAmountFor(recipe, key)));
        int recipeMark = ledger.checkpoint();
        int inputCount = adapter.inputCount(recipe);
        int recipeFail = NO_CYCLE;
        for (int inputIdx = 0; inputIdx < inputCount; inputIdx++) {
            List<I> alternatives = adapter.inputAlternatives(recipe, inputIdx);
            int altCount = alternatives.size();
            String[] altKeys = new String[altCount];
            long[] altAmounts = new long[altCount];
            for (int i = 0; i < altCount; i++) {
                I alt = alternatives.get(i);
                altKeys[i] = adapter.keyOf(alt);
                altAmounts[i] = adapter.requiredAmount(recipe, alt, crafts);
            }
            boolean supplied = false;
            int slotFail = NO_CYCLE;
            // Prefer an alternative already in stock over crafting an equivalent one.
            for (int pass = 0; pass < 2 && !supplied; pass++) {
                for (int i = 0; i < altCount; i++) {
                    boolean stocked = ledger.get(altKeys[i]) >= altAmounts[i];
                    if (stocked != (pass == 0)) {
                        continue;
                    }
                    if (!budget.visit()) {
                        ledger.rollback(recipeMark);
                        return mergeFail(recipeFail, NO_CYCLE | FLAG_BUDGET);
                    }
                    int altMark = ledger.checkpoint();
                    int res = searchCandidate(
                        alternatives.get(i), altKeys[i], altAmounts[i], ledger, activeDepth, callOrder,
                        depth + 1, maxDepth, adapter, budget, bookmarkedKeys, cache
                    );
                    if (res == OK) {
                        supplied = true;
                        // Greedy stock pick on a multi-alternative slot can skip an alternative
                        // whose crafting chain yields a byproduct needed by a later slot.
                        if (altCount > 1 && pass == 0) {
                            recipeFail |= FLAG_GREEDY_STOCK;
                        }
                        break;
                    }
                    ledger.rollback(altMark);
                    slotFail = mergeFail(slotFail, res);
                    if ((slotFail & FLAG_BUDGET) != 0) {
                        ledger.rollback(recipeMark);
                        return mergeFail(recipeFail, slotFail);
                    }
                }
            }
            if (!supplied) {
                ledger.rollback(recipeMark);
                return mergeFail(recipeFail, slotFail);
            }
        }
        adapter.creditOutputs(recipe, key, crafts, ledger);
        if (ledger.get(key) < missing) {
            ledger.rollback(recipeMark);
            return recipeFail;
        }
        ledger.consume(key, missing);
        return OK;
    }

    private static int mergeFail(int a, int b) {
        return Math.min(a & NO_CYCLE, b & NO_CYCLE) | ((a | b) & (FLAG_BUDGET | FLAG_DEPTH | FLAG_GREEDY_STOCK));
    }
}
