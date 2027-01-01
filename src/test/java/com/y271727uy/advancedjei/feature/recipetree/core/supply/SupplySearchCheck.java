package com.y271727uy.advancedjei.feature.recipetree.core.supply;

import com.y271727uy.computatio.api.math.SafeMath;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Differential fuzzer (against the original full-clone reference algorithm) and large-tree
 * stress benchmark for {@link SupplySearch}.
 */
public final class SupplySearchCheck {
    private record Item(String key, long amount) {}
    private record Input(List<Item> alternatives) {}
    private record Recipe(String id, List<Input> inputs, List<Item> outputs) {}

    private static final class World implements SupplySearch.Adapter<Recipe, Item> {
        SupplyGraph<Recipe, Item> graph;
        final Map<String, List<Recipe>> byOutput = new HashMap<>();

        void add(Recipe recipe) {
            Set<String> seen = new HashSet<>();
            for (Item out : recipe.outputs()) {
                if (seen.add(out.key())) {
                    byOutput.computeIfAbsent(out.key(), k -> new ArrayList<>()).add(recipe);
                }
            }
        }

        @Override
        public boolean isEmpty(Item item) {
            return item == null || item.amount() <= 0;
        }

        @Override
        public String keyOf(Item item) {
            return item.key();
        }

        @Override
        public List<Recipe> recipesFor(Item wanted, String key) {
            var recipes = byOutput.getOrDefault(key, List.of());
            return graph == null ? recipes : graph.candidates(key, recipes, false);
        }

        @Override
        public long outputAmountFor(Recipe recipe, String key) {
            long total = 0L;
            for (Item out : recipe.outputs()) {
                if (out.key().equals(key)) {
                    total = SafeMath.saturatingAdd(total, out.amount());
                }
            }
            return Math.max(1L, total);
        }

        @Override
        public int inputCount(Recipe recipe) {
            return recipe.inputs().size();
        }

        @Override
        public List<Item> inputAlternatives(Recipe recipe, int inputIndex) {
            return recipe.inputs().get(inputIndex).alternatives();
        }

        @Override
        public long requiredAmount(Recipe recipe, Item alternative, long crafts) {
            return SafeMath.saturatingMultiply(alternative.amount(), crafts);
        }

        @Override
        public void creditOutputs(Recipe recipe, String key, long crafts, SupplySearch.Ledger ledger) {
            for (Item out : recipe.outputs()) {
                ledger.add(out.key(), SafeMath.saturatingMultiply(out.amount(), crafts));
            }
        }
    }

    // Exact copy of the original full-clone CandidateSupply algorithm as the oracle.
    private static boolean referenceCanSupply(
        World world,
        Item wanted,
        String key,
        long required,
        Map<String, Long> available,
        Set<String> active,
        int depth,
        int maxDepth,
        CandidateSearchBudget budget,
        Set<String> bookmarkedKeys
    ) {
        if (budget == null || !budget.visit()) return false;
        if (wanted == null || wanted.amount() <= 0) return true;
        if (bookmarkedKeys != null && bookmarkedKeys.contains(key)) return true;
        long present = available.getOrDefault(key, 0L);
        if (present >= required) {
            setMap(available, key, present - required);
            return true;
        }
        if (depth >= maxDepth || !active.add(key)) return false;
        List<Recipe> recipes = world.recipesFor(wanted, key);
        if (recipes.isEmpty()) {
            active.remove(key);
            return false;
        }
        long missing = required - present;
        Map<String, Long> base = new LinkedHashMap<>(available);
        setMap(base, key, 0L);
        for (Recipe recipe : recipes) {
            if (!budget.visit()) break;
            if (referenceSupplyRecipe(world, recipe, key, missing, base, active, depth, maxDepth, budget, bookmarkedKeys)) {
                available.clear();
                available.putAll(base);
                active.remove(key);
                return true;
            }
        }
        active.remove(key);
        return false;
    }

    private static boolean referenceSupplyRecipe(
        World world,
        Recipe recipe,
        String key,
        long missing,
        Map<String, Long> available,
        Set<String> active,
        int depth,
        int maxDepth,
        CandidateSearchBudget budget,
        Set<String> bookmarks
    ) {
        long crafts = SafeMath.ceilDiv(missing, Math.max(1L, world.outputAmountFor(recipe, key)));
        Map<String, Long> branch = new LinkedHashMap<>(available);
        for (Input input : recipe.inputs()) {
            List<Item> alts = input.alternatives();
            int n = alts.size();
            String[] altKeys = new String[n];
            long[] altAmounts = new long[n];
            for (int i = 0; i < n; i++) {
                altKeys[i] = alts.get(i).key();
                altAmounts[i] = SafeMath.saturatingMultiply(alts.get(i).amount(), crafts);
            }
            boolean supplied = false;
            for (int pass = 0; pass < 2 && !supplied; pass++) {
                for (int i = 0; i < n; i++) {
                    boolean stocked = branch.getOrDefault(altKeys[i], 0L) >= altAmounts[i];
                    if (stocked != (pass == 0)) continue;
                    if (!budget.visit()) return false;
                    if (referenceCanSupply(world, alts.get(i), altKeys[i], altAmounts[i], branch, active,
                        depth + 1, maxDepth, budget, bookmarks)) {
                        supplied = true;
                        break;
                    }
                }
            }
            if (!supplied) return false;
        }
        for (Item out : recipe.outputs()) {
            long add = SafeMath.saturatingMultiply(out.amount(), crafts);
            setMap(branch, out.key(), SafeMath.saturatingAdd(branch.getOrDefault(out.key(), 0L), add));
        }
        if (branch.getOrDefault(key, 0L) < missing) return false;
        setMap(branch, key, Math.max(0L, branch.getOrDefault(key, 0L) - missing));
        available.clear();
        available.putAll(branch);
        return true;
    }

    private static void setMap(Map<String, Long> map, String key, long value) {
        if (value <= 0L) map.remove(key);
        else map.put(key, value);
    }

    private static World randomWorld(Random rng, int items, int recipes, boolean allowByproducts) {
        World world = new World();
        for (int r = 0; r < recipes; r++) {
            String outKey = "m" + rng.nextInt(items);
            long outAmt = 1 + rng.nextInt(4);
            List<Item> outputs = new ArrayList<>();
            outputs.add(new Item(outKey, outAmt));
            if (allowByproducts && rng.nextInt(4) == 0) {
                outputs.add(new Item("m" + rng.nextInt(items), 1 + rng.nextInt(2)));
            }
            int inCount = 1 + rng.nextInt(3);
            List<Input> inputs = new ArrayList<>();
            for (int i = 0; i < inCount; i++) {
                int altCount = rng.nextInt(3) == 0 ? 2 + rng.nextInt(3) : 1;
                List<Item> alts = new ArrayList<>();
                Set<String> used = new HashSet<>();
                for (int a = 0; a < altCount; a++) {
                    String k = "m" + rng.nextInt(items);
                    if (used.add(k)) {
                        alts.add(new Item(k, 1 + rng.nextInt(3)));
                    }
                }
                inputs.add(new Input(alts));
            }
            world.add(new Recipe("r" + r, inputs, outputs));
        }
        return world;
    }

    private static CandidateSearchBudget bigBudget() {
        CandidateSearchBudget budget = new CandidateSearchBudget();
        budget.remaining = 2_000_000;
        return budget;
    }

    private static void runFuzz(boolean allowByproducts, int worlds, int queriesPerWorld, int maxDepth) {
        Random rng = new Random(allowByproducts ? 202602L : 202601L);
        int okCount = 0;
        int failCount = 0;
        for (int w = 0; w < worlds; w++) {
            int itemCount = 10 + rng.nextInt(14);
            int recipeCount = 14 + rng.nextInt(20);
            World world = randomWorld(rng, itemCount, recipeCount, allowByproducts);
            Map<String, Long> stock = new LinkedHashMap<>();
            for (int i = 0; i < itemCount; i++) {
                if (rng.nextInt(3) == 0) {
                    stock.put("m" + i, 1L + rng.nextInt(6));
                }
            }
            Set<String> bookmarks = new HashSet<>();
            if (rng.nextInt(3) == 0) {
                bookmarks.add("m" + rng.nextInt(itemCount));
            }
            // Share one FailureCache across all queries on the same (world, stock, bookmarks)
            // exactly as RecipeTreeExpander does across an entire tree rebuild.
            SupplySearch.FailureCache cache = new SupplySearch.FailureCache();
            for (int q = 0; q < queriesPerWorld; q++) {
                String targetKey = "m" + rng.nextInt(itemCount);
                long req = 1L + rng.nextInt(6);
                int startDepth = rng.nextInt(Math.max(1, maxDepth - 2));
                Set<String> ancestors = new HashSet<>();
                if (rng.nextInt(4) == 0) {
                    ancestors.add("m" + rng.nextInt(itemCount));
                }
                Item wanted = new Item(targetKey, req);

                SupplySearch.Ledger ledger = new SupplySearch.Ledger(stock);
                // Also stress-test querying the shared FailureCache from a partially depleted stock S' <= S0!
                Map<String, Long> depletedStock = new LinkedHashMap<>(stock);
                if (q % 2 == 1) {
                    for (int d = 0; d < 3; d++) {
                        String dk = "m" + rng.nextInt(itemCount);
                        long have = depletedStock.getOrDefault(dk, 0L);
                        if (have > 0) {
                            long drop = 1L + rng.nextInt((int) Math.min(have, 3));
                            long left = have - drop;
                            setMap(depletedStock, dk, left);
                            ledger.set(dk, left);
                        }
                    }
                }
                Map<String, Long> refStock = new LinkedHashMap<>(depletedStock);
                CandidateSearchBudget refBudget = bigBudget();
                boolean refOk = referenceCanSupply(
                    world, wanted, targetKey, req, refStock, new HashSet<>(ancestors),
                    startDepth, maxDepth, refBudget, bookmarks
                );
                if (refBudget.exhausted()) continue;

                CandidateSearchBudget optBudget = bigBudget();
                if (!allowByproducts) {
                    var limits = bigBudget();
                    if (q % 3 == 0) limits.graphNodes = 2;
                    if (q % 3 == 1) limits.graphOptions = 7;
                    var sliced = new SupplyGraph<>(List.of(wanted), world, stock, bookmarks, limits, false, true);
                    int frames = 0;
                    while (!sliced.advance(Long.MAX_VALUE, 1 + q % 4)) {
                        if (++frames > 32) throw new AssertionError("stalled discovery");
                    }
                    world.graph = sliced;
                }
                boolean optOk = SupplySearch.canSupply(
                    wanted, targetKey, req, ledger, ancestors,
                    startDepth, maxDepth, world, optBudget, bookmarks, cache
                );
                world.graph = null;
                if (optBudget.exhausted()) continue;

                if (refOk != optOk) {
                    throw new AssertionError("Mismatch (allowByproducts=" + allowByproducts
                        + ", world=" + w + ", query=" + q + ", target=" + targetKey + "*" + req
                        + ", depth=" + startDepth + ", ancestors=" + ancestors
                        + "): ref=" + refOk + " opt=" + optOk);
                }
                if (refOk) {
                    okCount++;
                    Map<String, Long> optStock = ledger.snapshot();
                    if (!refStock.equals(optStock)) {
                        throw new AssertionError("Post-stock mismatch (world=" + w + ", query=" + q
                            + "): ref=" + refStock + " opt=" + optStock);
                    }
                } else {
                    failCount++;
                    // Failed search must leave the overlay ledger completely rolled back.
                    if (!depletedStock.equals(ledger.snapshot()) || ledger.hasSurplus()) {
                        throw new AssertionError("Ledger dirty after failure (world=" + w + ", query=" + q + ")");
                    }
                }
            }
        }
        System.out.println("Fuzz (byproducts=" + allowByproducts + ") OK: "
            + okCount + " supplied, " + failCount + " failed across " + worlds + " worlds");
    }

    /**
     * Simulates expanding a 384-node recipe tree when connected to a 5,000-item AE2/RS network,
     * with wide ore-dict tags (20 alternatives) and shared dead-end subgraphs.
     */
    private static void runStressBenchmark() {
        World world = new World();
        Map<String, Long> hugeStock = new LinkedHashMap<>(8192);
        for (int i = 0; i < 5000; i++) {
            hugeStock.put("net_item_" + i, 64L + (i % 512));
        }

        // Build a shared uncraftable dead-end DAG (depth 5, branching 3) referenced by many tags.
        for (int d = 0; d < 5; d++) {
            for (int i = 0; i < 12; i++) {
                String out = "dead_" + d + "_" + i;
                for (int alt = 0; alt < 2; alt++) {
                    List<Input> ins = new ArrayList<>();
                    for (int k = 0; k < 2; k++) {
                        String child = d == 4 ? "missing_leaf_" + ((i + k + alt) % 8)
                            : "dead_" + (d + 1) + "_" + ((i * 2 + k + alt) % 12);
                        ins.add(new Input(List.of(new Item(child, 1))));
                    }
                    world.add(new Recipe("r_" + out + "_" + alt, ins, List.of(new Item(out, 1))));
                }
            }
        }
        // Build craftable chains that succeed at the end of a tag list.
        for (int i = 0; i < 40; i++) {
            world.add(new Recipe("r_good_mid_" + i,
                List.of(new Input(List.of(new Item("net_item_" + (i * 7), 2))),
                        new Input(List.of(new Item("net_item_" + (i * 7 + 1), 1)))),
                List.of(new Item("good_mid_" + i, 1))));
            world.add(new Recipe("r_good_top_" + i,
                List.of(new Input(List.of(new Item("good_mid_" + i, 1))),
                        new Input(List.of(new Item("net_item_" + (i * 7 + 2), 1)))),
                List.of(new Item("good_top_" + i, 1))));
        }

        // Prepare 384 multi-alternative tag queries (simulating expanding a full MAX_NODES=384 tree).
        List<List<Item>> queries = new ArrayList<>(384);
        for (int q = 0; q < 384; q++) {
            List<Item> alts = new ArrayList<>(16);
            for (int a = 0; a < 12; a++) {
                alts.add(new Item("dead_0_" + ((q + a) % 12), 1));
            }
            alts.add(new Item("good_top_" + (q % 40), 1));
            queries.add(alts);
        }

        // Warmup
        for (int w = 0; w < 2; w++) {
            SupplySearch.FailureCache cache = new SupplySearch.FailureCache();
            CandidateSearchBudget b = new CandidateSearchBudget();
            for (List<Item> alts : queries) {
                for (Item alt : alts) {
                    if (SupplySearch.canSupply(alt, alt.key(), alt.amount(),
                        new SupplySearch.Ledger(hugeStock), Set.of(), 0,
                        CandidateSupply.MAX_CANDIDATE_SEARCH_DEPTH, world, b, Set.of(), cache)) {
                        break;
                    }
                    if (b.exhausted()) break;
                }
            }
        }

        // Benchmark Reference (full-clone, no cache) with realistic 4096 tree budget
        long refStart = System.nanoTime();
        CandidateSearchBudget refBudget = new CandidateSearchBudget();
        int refSolved = 0;
        for (List<Item> alts : queries) {
            if (refBudget.exhausted()) break;
            for (Item alt : alts) {
                Map<String, Long> trial = new LinkedHashMap<>(hugeStock);
                if (referenceCanSupply(world, alt, alt.key(), alt.amount(), trial, new HashSet<>(),
                    0, CandidateSupply.MAX_CANDIDATE_SEARCH_DEPTH, refBudget, Set.of())) {
                    refSolved++;
                    break;
                }
                if (refBudget.exhausted()) break;
            }
        }
        long refNanos = System.nanoTime() - refStart;

        // Benchmark Optimized (Overlay Ledger + FailureCache) with same 4096 tree budget
        long optStart = System.nanoTime();
        CandidateSearchBudget optBudget = new CandidateSearchBudget();
        SupplySearch.FailureCache cache = new SupplySearch.FailureCache();
        int optSolved = 0;
        for (List<Item> alts : queries) {
            if (optBudget.exhausted()) break;
            for (Item alt : alts) {
                SupplySearch.Ledger ledger = new SupplySearch.Ledger(hugeStock);
                if (SupplySearch.canSupply(alt, alt.key(), alt.amount(), ledger, Set.of(),
                    0, CandidateSupply.MAX_CANDIDATE_SEARCH_DEPTH, world, optBudget, Set.of(), cache)) {
                    optSolved++;
                    break;
                }
                if (optBudget.exhausted()) break;
            }
        }
        long optNanos = System.nanoTime() - optStart;

        // Benchmark Hypergraph-pruned (shared SupplyGraph.Memory + Overlay Ledger + FailureCache)
        long graphStart = System.nanoTime();
        CandidateSearchBudget graphBudget = new CandidateSearchBudget();
        SupplySearch.FailureCache graphCache = new SupplySearch.FailureCache();
        var memory = new SupplyGraph.Memory<Recipe, Item>();
        int graphSolved = 0;
        for (List<Item> alts : queries) {
            if (graphBudget.exhausted()) break;
            var g = new SupplyGraph<>(alts, world, hugeStock, Set.of(), graphBudget, false, false, memory);
            world.graph = g;
            for (Item alt : alts) {
                if (g.impossible(alt.key())) continue;
                SupplySearch.Ledger ledger = new SupplySearch.Ledger(hugeStock);
                if (SupplySearch.canSupply(alt, alt.key(), alt.amount(), ledger, Set.of(),
                    0, CandidateSupply.MAX_CANDIDATE_SEARCH_DEPTH, world, graphBudget, Set.of(), graphCache)) {
                    graphSolved++;
                    break;
                }
                if (graphBudget.exhausted()) break;
            }
            world.graph = null;
        }
        long graphNanos = System.nanoTime() - graphStart;

        System.out.printf("Stress (5000 stock x %d wide-tag queries, budget=4096):%n", queries.size());
        System.out.printf("  Reference  : %6.2f ms, solved=%d/%d, visits=%d%n",
            refNanos / 1_000_000.0, refSolved, queries.size(), CandidateSupply.MAX_CANDIDATE_SEARCH_VISITS - refBudget.remaining);
        System.out.printf("  Optimized  : %6.2f ms, solved=%d/%d, visits=%d%n",
            optNanos / 1_000_000.0, optSolved, queries.size(), CandidateSupply.MAX_CANDIDATE_SEARCH_VISITS - optBudget.remaining);
        System.out.printf("  Hypergraph : %6.2f ms, solved=%d/%d, visits=%d%n",
            graphNanos / 1_000_000.0, graphSolved, queries.size(), CandidateSupply.MAX_CANDIDATE_SEARCH_VISITS - graphBudget.remaining);
        if (optSolved < queries.size() || graphSolved < queries.size()) {
            throw new AssertionError("Optimized/Hypergraph search should solve all " + queries.size()
                + " queries, got opt=" + optSolved + " graph=" + graphSolved);
        }

        // Cold-start multi-recipe dead-end benchmark (1 item with 40 dead recipes + 1 valid recipe at end).
        World multiWorld = new World();
        Map<String, Long> smallStock = Map.of("base_ore", 64L);
        for (int r = 0; r < 40; r++) {
            String midA = "dead_mid_a_" + r;
            String midB = "dead_mid_b_" + r;
            multiWorld.add(new Recipe("dead_top_" + r,
                List.of(new Input(List.of(new Item(midA, 1))), new Input(List.of(new Item(midB, 1)))),
                List.of(new Item("target_item", 1))));
            for (int k = 0; k < 3; k++) {
                multiWorld.add(new Recipe("dead_a_" + r + "_" + k,
                    List.of(new Input(List.of(new Item("base_ore", 1))), new Input(List.of(new Item("unobtainable_" + r, 1)))),
                    List.of(new Item(midA, 1))));
                multiWorld.add(new Recipe("dead_b_" + r + "_" + k,
                    List.of(new Input(List.of(new Item("base_ore", 1)))),
                    List.of(new Item(midB, 1))));
            }
        }
        multiWorld.add(new Recipe("valid_top",
            List.of(new Input(List.of(new Item("base_ore", 2)))),
            List.of(new Item("target_item", 1))));
        Item targetItem = new Item("target_item", 1);

        int coldRuns = 500;
        long plainColdNanos = 0, graphColdNanos = 0;
        int plainColdVisits = 0, graphColdVisits = 0;
        for (int r = 0; r < coldRuns; r++) {
            CandidateSearchBudget b1 = new CandidateSearchBudget();
            long t0 = System.nanoTime();
            boolean ok1 = SupplySearch.canSupply(targetItem, "target_item", 1L, new SupplySearch.Ledger(smallStock),
                Set.of(), 0, CandidateSupply.MAX_CANDIDATE_SEARCH_DEPTH, multiWorld, b1, Set.of(), new SupplySearch.FailureCache());
            plainColdNanos += System.nanoTime() - t0;
            plainColdVisits += CandidateSupply.MAX_CANDIDATE_SEARCH_VISITS - b1.remaining;
            if (!ok1) throw new AssertionError("plain cold failed");

            CandidateSearchBudget b2 = new CandidateSearchBudget();
            long t1 = System.nanoTime();
            var g = new SupplyGraph<>(List.of(targetItem), multiWorld, smallStock, Set.of(), b2, true);
            multiWorld.graph = g;
            boolean ok2 = false;
            for (var rec : g.candidates("target_item", multiWorld.recipesFor(targetItem, "target_item"), true)) {
                if (SupplySearch.supplyRecipe(rec, "target_item", 1L, new SupplySearch.Ledger(smallStock),
                    Set.of(), 0, CandidateSupply.MAX_CANDIDATE_SEARCH_DEPTH, multiWorld, b2, Set.of(), new SupplySearch.FailureCache())) {
                    ok2 = true;
                    break;
                }
            }
            multiWorld.graph = null;
            graphColdNanos += System.nanoTime() - t1;
            graphColdVisits += CandidateSupply.MAX_CANDIDATE_SEARCH_VISITS - b2.remaining;
            if (!ok2) throw new AssertionError("graph cold failed");
        }
        System.out.printf("Cold multi-recipe (40 dead + 1 valid x %d runs):%n", coldRuns);
        System.out.printf("  Without SupplyGraph: %6.2f ms, avg visits=%.1f%n",
            plainColdNanos / 1_000_000.0, plainColdVisits / (double) coldRuns);
        System.out.printf("  With SupplyGraph   : %6.2f ms, avg visits=%.1f%n",
            graphColdNanos / 1_000_000.0, graphColdVisits / (double) coldRuns);
    }

    private static void runAdversarialChecks() {
        // Adversarial case: greedy multi-alternative stock pick skips a byproduct-producing alternative
        // (e.g. a recipe whose secondary output/container remainder is not indexed as a primary producer of gem).
        // Failing on S0={A:1, ore:1} must NOT poison the cache for S1={ore:1} where B's recipe produces gem.
        World world = new World();
        world.add(new Recipe("make_goal",
            List.of(
                new Input(List.of(new Item("A", 1), new Item("B", 1))),
                new Input(List.of(new Item("gem", 1)))
            ),
            List.of(new Item("goal", 1))));
        world.byOutput.computeIfAbsent("B", k -> new ArrayList<>()).add(new Recipe("make_B",
            List.of(new Input(List.of(new Item("ore", 1)))),
            List.of(new Item("B", 1), new Item("gem", 1))));

        Map<String, Long> s0 = Map.of("A", 1L, "ore", 1L);
        SupplySearch.FailureCache cache = new SupplySearch.FailureCache();
        boolean first = SupplySearch.canSupply(
            new Item("goal", 1), "goal", 1L, new SupplySearch.Ledger(s0), Set.of(),
            0, 6, world, bigBudget(), Set.of(), cache
        );
        if (first) throw new AssertionError("Expected greedy S0 query to fail");

        SupplySearch.Ledger depleted = new SupplySearch.Ledger(s0);
        depleted.set("A", 0L);
        boolean second = SupplySearch.canSupply(
            new Item("goal", 1), "goal", 1L, depleted, Set.of(),
            0, 6, world, bigBudget(), Set.of(), cache
        );
        if (!second) throw new AssertionError("Greedy byproduct adversarial case was wrongly cached!");
        System.out.println("Adversarial checks OK");
    }

    private static void checkGraph() {
        var world = new World();
        Item goal = new Item("goal", 1), mid = new Item("mid", 1), ore = new Item("ore", 1);
        Item absent = new Item("absent", 1);
        var slow = new Recipe("slow", List.of(new Input(List.of(mid))), List.of(goal));
        var fast = new Recipe("fast", List.of(new Input(List.of(absent, ore))), List.of(goal));
        var dead = new Recipe("dead", List.of(new Input(List.of(ore)), new Input(List.of(absent))), List.of(goal));
        world.add(slow);
        world.add(fast);
        world.add(dead);
        world.add(new Recipe("mid", List.of(new Input(List.of(ore))), List.of(mid)));
        var stock = Map.of("ore", 1L);
        var graph = new SupplyGraph<>(List.of(goal), world, stock, Set.of(), bigBudget(), true);
        var all = world.recipesFor(goal, "goal");
        if (!graph.candidates("goal", all, true).equals(List.of(fast, slow))
            || !graph.candidates("goal", all, false).equals(List.of(slow, fast))
            || !graph.blockedInputs("goal", dead).equals(List.of(1))) throw new AssertionError("routes");
        var slicedBudget = bigBudget();
        var sliced = new SupplyGraph<>(List.of(goal), world, stock, Set.of(), slicedBudget, true, true);
        int before = slicedBudget.graphNodes;
        if (sliced.advance(Long.MIN_VALUE, 4) || slicedBudget.graphNodes != before)
            throw new AssertionError("expired deadline consumed work");
        for (int i = 1; i <= 4; i++) {
            boolean done = sliced.advance(Long.MAX_VALUE, 1);
            if (done != (i == 4) || slicedBudget.graphNodes != before - i)
                throw new AssertionError("frontier restarted or overran quota");
        }
        if (!sliced.advance(Long.MAX_VALUE, 1) || slicedBudget.graphNodes != before - 4
            || !sliced.candidates("goal", all, true).equals(graph.candidates("goal", all, true))
            || !sliced.blockedInputs("goal", dead).equals(List.of(1)))
            throw new AssertionError("incremental result differs");
        var partial = bigBudget();
        partial.graphNodes = 1;
        if (!new SupplyGraph<>(List.of(goal), world, stock, Set.of(), partial, true)
            .candidates("goal", all, false).equals(all)) throw new AssertionError("unknown pruned");
        world.graph = graph;
        var ledger = new SupplySearch.Ledger(stock);
        if (SupplySearch.canSupply(goal, "goal", 2, ledger, Set.of(), 0, 6, world, bigBudget(), Set.of(), null)
            || !ledger.snapshot().equals(stock)) throw new AssertionError("amount or rollback");
        world.graph = null;

        // Shared memory reuse: unranked query must not poison a subsequent ranked query's step preference,
        // while proven impossible nodes and blocked edges are reused with zero further exploration.
        var sharedMem = new SupplyGraph.Memory<Recipe, Item>();
        var memBudget = bigBudget();
        var gUnranked = new SupplyGraph<>(List.of(goal, absent), world, stock, Set.of(), memBudget, false, false, sharedMem);
        if (!gUnranked.impossible("absent") || gUnranked.impossible("goal")) throw new AssertionError("mem unranked");
        int afterFirst = memBudget.graphNodes;
        var gRepeat = new SupplyGraph<>(List.of(goal, absent), world, stock, Set.of(), memBudget, false, false, sharedMem);
        if (memBudget.graphNodes != afterFirst || !gRepeat.impossible("absent")
            || !gRepeat.candidates("goal", all, false).equals(List.of(slow, fast)))
            throw new AssertionError("mem unranked cache hit");
        var gRanked = new SupplyGraph<>(List.of(goal), world, stock, Set.of(), memBudget, true, false, sharedMem);
        if (!gRanked.candidates("goal", all, true).equals(List.of(fast, slow)))
            throw new AssertionError("mem ranked preference");
        int afterRanked = memBudget.graphNodes;
        var gRankedHit = new SupplyGraph<>(List.of(goal), world, stock, Set.of(), memBudget, true, false, sharedMem);
        if (memBudget.graphNodes != afterRanked || !gRankedHit.candidates("goal", all, true).equals(List.of(fast, slow)))
            throw new AssertionError("mem ranked cache hit");
    }

    public static void main(String[] args) {
        checkGraph();
        runAdversarialChecks();
        runFuzz(false, 3000, 12, 6);
        runFuzz(true, 3000, 12, 6);
        runStressBenchmark();
        System.out.println("supply search OK");
    }
}
