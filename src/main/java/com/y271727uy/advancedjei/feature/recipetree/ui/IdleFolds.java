package com.y271727uy.advancedjei.feature.recipetree.ui;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Branches drawn without their inputs because the plan never makes them. The set is only replaced by
 * {@link #update}, so one layout sees the same children from its first pass to its last.
 */
final class IdleFolds<T> {
    private Set<T> folded = Set.of();

    boolean contains(T node) { return folded.contains(node); }

    void clear() { folded = Set.of(); }

    /** Returns whether the canvas needs a new layout. */
    boolean update(T root, Function<T, List<T>> children, Predicate<T> idle) {
        Set<T> next = Collections.newSetFromMap(new IdentityHashMap<>());
        collect(root, children, idle, next);
        boolean changed = next.size() != folded.size() || !next.stream().allMatch(folded::contains);
        folded = next;
        return changed;
    }

    private static <T> void collect(T node, Function<T, List<T>> children, Predicate<T> idle, Set<T> found) {
        if (idle.test(node)) {
            found.add(node);
            return;
        }
        for (T child : children.apply(node)) collect(child, children, idle, found);
    }

    /** Whether {@code a} shows all inputs that {@code b} does. Both must be copies of the same branch. */
    boolean covers(T a, T b, Function<T, List<T>> shown) {
        if (contains(b)) return true;
        if (contains(a)) return false;
        var left = shown.apply(a);
        var right = shown.apply(b);
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            if (!covers(left.get(i), right.get(i), shown)) return false;
        }
        return true;
    }

    /** Whether the same inputs are drawn below both copies. */
    static <T> boolean sameShape(T a, T b, Function<T, List<T>> shown) {
        var left = shown.apply(a);
        var right = shown.apply(b);
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            if (!sameShape(left.get(i), right.get(i), shown)) return false;
        }
        return true;
    }
}
