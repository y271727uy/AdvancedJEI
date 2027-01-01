package com.y271727uy.advancedjei.feature.recipetree.ui;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/** Display-only projection of an already laid out tree. Never changes the planner's edges. */
final class LocalTreeMerge<T> {
    private static final int LIMIT = 4;
    private final Map<T, List<T>> groups = new IdentityHashMap<>();
    private final Map<T, T> aliases = new IdentityHashMap<>();
    private final Map<T, Integer> ports = new IdentityHashMap<>();

    List<T> members(T node) { return groups.get(node); }
    T representative(T node) { return aliases.getOrDefault(node, node); }
    boolean hidden(T node) { return aliases.containsKey(node); }
    boolean incoming(T node) { return ports.containsKey(node); }
    int port(T node, int x) { return ports.getOrDefault(node, x); }

    // Combine complete local groups without losing aliases used by stats and editing.
    void join(T target, T source, Function<T, List<T>> children) {
        var joined = groups.computeIfAbsent(target, t -> new ArrayList<>(List.of(t)));
        var copies = groups.remove(source);
        if (copies == null) copies = List.of(source);
        joined.addAll(copies);
        for (var copy : copies) aliases.put(copy, target);
        var a = children.apply(target);
        var b = children.apply(source);
        for (int i = 0; i < a.size(); i++) join(a.get(i), b.get(i), children);
    }

    void clear() {
        groups.clear();
        aliases.clear();
        ports.clear();
    }

    private record Edge<T>(T node, int parent) {}

    void collect(T root, int range, ToIntFunction<T> x, Function<T, List<T>> children,
                 Predicate<T> eligible, BiPredicate<T, T> sameBranch) {
        collect(root, range, x, children, eligible, sameBranch, (a, b) -> true);
    }

    /**
     * @param covers whether the first of two such branches shows all that is drawn below the second. A copy may be
     *               drawn without some inputs because another one provides for it, and then joins that one.
     */
    void collect(T root, int range, ToIntFunction<T> x, Function<T, List<T>> children,
                 Predicate<T> eligible, BiPredicate<T, T> sameBranch, BiPredicate<T, T> covers) {
        clear();
        List<T> parents = List.of(root);
        while (!parents.isEmpty()) {
            List<Edge<T>> row = new ArrayList<>();
            for (int i = 0; i < parents.size(); i++) {
                for (T child : children.apply(parents.get(i))) row.add(new Edge<>(child, i));
            }
            // The row already lists every incoming edge in parent order. Consecutive
            // ports from distinct parents may span a leaf (e.g. coolant) in the row
            // above: it has no outgoing leg that could cross the junction.
            // Only the new horizontal link between ports adds length. Parent
            // centers may be far apart because of unrelated inputs on either side.
            // Keep every original slot in the scan, including members already hidden.
            for (int start = 0; start < row.size();) {
                var first = row.get(start);
                int end = start + 1;
                // Shows all that any copy found so far does.
                T model = first.node;
                if (free(first.node) && eligible.test(first.node)) {
                    while (end < row.size() && end - start < LIMIT) {
                        var next = row.get(end);
                        if (next.parent == row.get(end - 1).parent
                            || x.applyAsInt(next.node) - x.applyAsInt(first.node) > range
                            || !free(next.node) || !eligible.test(next.node)
                            || !sameBranch.test(model, next.node)) break;
                        if (!covers.test(model, next.node)) {
                            if (!covers.test(next.node, model)) break;
                            model = next.node;
                        }
                        end++;
                    }
                }
                if (end > start + 1) {
                    List<T> nodes = new ArrayList<>(end - start);
                    for (int i = start; i < end; i++) {
                        T node = row.get(i).node;
                        nodes.add(node);
                        ports.put(node, x.applyAsInt(node));
                    }
                    if (model != first.node && nodes.remove(model)) nodes.add(0, model);
                    share(nodes, children);
                }
                start = end;
            }
            parents = new ArrayList<>(row.size());
            for (var edge : row) parents.add(edge.node);
        }
    }

    private boolean free(T node) {
        return !groups.containsKey(node) && !hidden(node);
    }

    private void share(List<T> nodes, Function<T, List<T>> children) {
        T head = nodes.get(0);
        groups.put(head, nodes);
        for (int i = 1; i < nodes.size(); i++) aliases.put(nodes.get(i), head);
        var first = children.apply(head);
        if (first.isEmpty()) return;
        List<List<T>> branches = nodes.stream().map(children).filter(branch -> !branch.isEmpty()).toList();
        if (branches.size() < 2) return;
        for (int i = 0; i < first.size(); i++) {
            List<T> next = new ArrayList<>(nodes.size());
            for (var branch : branches) next.add(branch.get(i));
            share(next, children);
        }
    }
}
