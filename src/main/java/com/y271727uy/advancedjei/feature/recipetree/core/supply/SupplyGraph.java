package com.y271727uy.advancedjei.feature.recipetree.core.supply;

import com.y271727uy.computatio.api.implicatio.Implicatio;
import com.y271727uy.computatio.api.implicatio.Reach;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A bounded, optimistic prefilter for single-output workbench searches. Never certifies amounts. */
final class SupplyGraph<R, I> {
    record Edge<R>(String output, R recipe) {}

    /**
     * Incremental hypergraph and monotonic reachability facts reused across sibling queries
     * against one stock and bookmark snapshot.
     */
    static final class Memory<R, I> {
        final Implicatio.Builder<String, Edge<R>> builder = Implicatio.builder();
        final Map<String, I> items = new LinkedHashMap<>();
        final ArrayDeque<String> frontier = new ArrayDeque<>();
        final Set<String> queued = new HashSet<>();
        final Set<String> expanded = new HashSet<>();
        final Set<String> expandedAsRoot = new HashSet<>();
        final Set<String> complete = new HashSet<>();
        final Set<String> impossible = new HashSet<>();
        final Set<String> reachable = new HashSet<>();
        final Map<String, Map<R, List<Integer>>> blocked = new HashMap<>();
        final Map<String, R> preferred = new HashMap<>();
        final Set<String> ranked = new HashSet<>();
    }

    private final Memory<R, I> memory;
    private final SupplySearch.Adapter<R, I> source;
    private R preferred;
    private final Map<String, Long> stock;
    private final Set<String> bookmarks;
    private final CandidateSearchBudget budget;
    private final boolean rank;
    private final List<String> roots;
    private final Set<String> rootSet;
    private boolean pending;
    private int remaining;

    SupplyGraph(Collection<I> targets, SupplySearch.Adapter<R, I> source, Map<String, Long> stock,
                Set<String> bookmarks, CandidateSearchBudget budget, boolean rank) {
        this(targets, source, stock, bookmarks, budget, rank, false, null);
    }

    SupplyGraph(Collection<I> targets, SupplySearch.Adapter<R, I> source, Map<String, Long> stock,
                Set<String> bookmarks, CandidateSearchBudget budget, boolean rank, boolean deferred) {
        this(targets, source, stock, bookmarks, budget, rank, deferred, null);
    }

    SupplyGraph(Collection<I> targets, SupplySearch.Adapter<R, I> source, Map<String, Long> stock,
                Set<String> bookmarks, CandidateSearchBudget budget, boolean rank, boolean deferred,
                Memory<R, I> shared) {
        this.source = source;
        this.stock = stock;
        this.bookmarks = bookmarks;
        this.budget = budget;
        this.rank = rank;
        this.memory = shared != null ? shared : new Memory<>();
        if (targets.size() > 64) {
            roots = List.of();
            rootSet = Set.of();
            return;
        }
        var targetKeys = new ArrayList<String>(targets.size());
        var unique = new HashSet<String>();
        for (I item : targets) {
            String key = source.keyOf(item);
            this.memory.items.putIfAbsent(key, item);
            if (unique.add(key)) targetKeys.add(key);
        }
        roots = List.copyOf(targetKeys);
        rootSet = unique;

        if (rank && roots.size() == 1) {
            String root = roots.get(0);
            if (this.memory.impossible.contains(root) || this.memory.ranked.contains(root)) {
                preferred = this.memory.preferred.get(root);
                return;
            }
        } else if (!rank) {
            boolean allResolved = true;
            for (String id : roots) {
                if (!this.memory.impossible.contains(id) && !this.memory.reachable.contains(id)) {
                    allResolved = false;
                    break;
                }
            }
            if (allResolved) return;
        }

        if (budget.exhausted() || budget.graphNodes <= 0 || budget.graphOptions <= 0) {
            return;
        }

        for (String id : roots) {
            boolean needsRootExpansion = !this.memory.complete.contains(id)
                && (!this.memory.expanded.contains(id)
                    || (stock.getOrDefault(id, 0L) > 0 && !this.memory.expandedAsRoot.contains(id)));
            if (needsRootExpansion && this.memory.queued.add(id)) {
                this.memory.frontier.add(id);
            }
        }
        pending = true;
        remaining = budget.graphNodes;
        if (!deferred) advance(Long.MAX_VALUE, Integer.MAX_VALUE);
    }

    // Keep the BFS frontier between client frames and across sibling queries in the same expansion.
    boolean advance(long deadline, int quota) {
        if (!pending) return true;
        while (remaining > 0 && !memory.frontier.isEmpty() && budget.graphOptions > 0) {
            if (quota-- <= 0 || System.nanoTime() >= deadline) return false;
            expandOne();
            remaining--;
            budget.graphNodes--;
        }
        if (System.nanoTime() >= deadline) return false;
        finish();
        pending = false;
        return true;
    }

    private void expandOne() {
        String key = memory.frontier.peek();
        boolean isRoot = rootSet.contains(key);
        // Stock and bookmarks are terminal for reachability, even if exact amounts run short.
        if (bookmarks.contains(key) || (stock.getOrDefault(key, 0L) > 0 && !isRoot)) {
            memory.frontier.poll();
            memory.queued.remove(key);
            memory.expanded.add(key);
            return;
        }
        // A container credited by the ledger can also supply fluid outside this graph.
        if (key.startsWith("fluid:") || budget.graphOptions <= 0) {
            memory.frontier.poll();
            memory.queued.remove(key);
            memory.expanded.add(key);
            if (isRoot) memory.expandedAsRoot.add(key);
            return;
        }
        // Fetch recipes before mutating queue state so CandidateSearchBudget.Waiting leaves key at front.
        List<R> recipes = source.recipesFor(memory.items.get(key), key);
        memory.frontier.poll();
        memory.queued.remove(key);
        memory.expanded.add(key);
        if (isRoot) memory.expandedAsRoot.add(key);

        for (R recipe : recipes) {
            if (--budget.graphOptions < 0) return;
            var inputs = new ArrayList<List<String>>();
            for (int slot = 0; slot < source.inputCount(recipe); slot++) {
                var choices = source.inputAlternatives(recipe, slot);
                if (choices.size() > budget.graphOptions) return;
                budget.graphOptions -= choices.size();
                var options = new ArrayList<String>(choices.size());
                for (I item : choices) {
                    if (source.isEmpty(item)) return;
                    String id = source.keyOf(item);
                    memory.items.putIfAbsent(id, item);
                    if (!memory.expanded.contains(id) && memory.queued.add(id)) {
                        memory.frontier.add(id);
                    }
                    options.add(id);
                }
                inputs.add(options);
            }
            memory.builder.edge(new Edge<>(key, recipe), inputs, List.of(key));
        }
        memory.complete.add(key);
    }

    private void finish() {
        var graph = memory.builder.build();
        var optimistic = new HashSet<String>();
        boolean allConcrete = true;
        for (String id : memory.items.keySet()) {
            boolean concrete = stock.getOrDefault(id, 0L) > 0 || bookmarks.contains(id);
            if (concrete) {
                optimistic.add(id);
            } else if (!memory.complete.contains(id)) {
                // Even a partially read producer list may contain another way to make this item.
                allConcrete = false;
                optimistic.add(id);
            }
        }
        Reach<String, Edge<R>> reach = graph.reach(optimistic);
        for (String id : memory.complete) {
            if (!reach.contains(id)) memory.impossible.add(id);
        }
        if (allConcrete) {
            memory.reachable.addAll(reach.nodes());
        } else {
            // Even when other branches are still unexplored, nodes with a concrete route stay reusable.
            var concreteStarts = new HashSet<String>();
            for (String id : memory.items.keySet()) {
                if (stock.getOrDefault(id, 0L) > 0 || bookmarks.contains(id)) concreteStarts.add(id);
            }
            if (!concreteStarts.isEmpty()) {
                memory.reachable.addAll(graph.reach(concreteStarts).nodes());
            }
        }
        for (var failure : reach.blocked()) {
            var edge = failure.edge();
            if (memory.complete.contains(edge.output())) {
                memory.blocked.computeIfAbsent(edge.output(), ignored -> new IdentityHashMap<>())
                    .put(edge.recipe(), failure.inputs());
            }
        }
        if (rank && roots.size() == 1 && !memory.impossible.contains(roots.get(0))) {
            String root = roots.get(0);
            // Skip route pricing when reachability already leaves at most one complete producer.
            int viable = 0;
            for (var edge : reach.edges()) {
                if (edge.output().equals(root) && ++viable > 1) break;
            }
            if (viable > 1 || (viable == 1 && !memory.complete.contains(root))) {
                // Only concrete routes can earn priority. Estimate crafting steps, ignoring batch sizes.
                var starts = new HashMap<String, Double>();
                for (String id : memory.items.keySet()) {
                    if (stock.getOrDefault(id, 0L) > 0 || bookmarks.contains(id)) starts.put(id, 0.0);
                }
                starts.remove(root);
                var pricing = graph.prices(roots, starts, (edge, inputs, output) -> {
                    double steps = 1;
                    for (double input : inputs) steps += input;
                    return steps;
                });
                pricing.route(roots).ifPresent(route -> {
                    if (!route.isEmpty()) preferred = route.get(route.size() - 1).edge().recipe();
                });
            }
            if (allConcrete && memory.complete.contains(root)) {
                memory.ranked.add(root);
                if (preferred != null) memory.preferred.put(root, preferred);
            }
        }
    }

    boolean impossible(String key) {
        return memory.impossible.contains(key);
    }

    List<Integer> blockedInputs(String key, R recipe) {
        var cached = memory.blocked.get(key);
        return cached == null ? List.of() : cached.getOrDefault(recipe, List.of());
    }

    List<R> candidates(String key, List<R> recipes, boolean rank) {
        if (impossible(key)) return List.of();
        if (!memory.blocked.containsKey(key) && (!rank || preferred == null)) return recipes;
        var result = new ArrayList<R>();
        for (R recipe : recipes) {
            if (!blockedInputs(key, recipe).isEmpty()) continue;
            if (rank && recipe == preferred) result.add(0, recipe);
            else result.add(recipe);
        }
        return result;
    }
}
