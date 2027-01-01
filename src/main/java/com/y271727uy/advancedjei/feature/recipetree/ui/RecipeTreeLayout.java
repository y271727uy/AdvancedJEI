package com.y271727uy.advancedjei.feature.recipetree.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * Linear-time O(N) compact tree layout (Buchheim et al. improvement of Reingold-Tilford)
 * adapted for variable-width nodes (e.g. 44px recipe nodes mixed with 18px leaf nodes).
 *
 * <p>Decoupled from Minecraft/UI classes so layout invariants (zero overlap, parent centering,
 * sibling ordering, and width compaction) can be exhaustively fuzz-tested standalone.
 */
public final class RecipeTreeLayout {
    private RecipeTreeLayout() {
    }

    @FunctionalInterface
    public interface PositionConsumer<T> {
        void accept(T node, int x, int y, int depth);
    }

    private static final class Box<T> {
        final T value;
        final Box<T> parent;
        final int number;
        final int width;
        final List<Box<T>> children = new ArrayList<>();
        Box<T> leftSibling;
        Box<T> thread;
        Box<T> ancestor;
        double prelim;
        double mod;
        double shift;
        double change;

        Box(T value, Box<T> parent, int number, int width) {
            this.value = value;
            this.parent = parent;
            this.number = number;
            this.width = width;
            this.ancestor = this;
        }

        Box<T> firstSibling() {
            return parent == null || parent.children.isEmpty() ? null : parent.children.get(0);
        }
    }

    /**
     * Computes compact coordinates for the visible tree rooted at {@code root} and invokes
     * {@code consumer} in pre-order. Returns the maximum depth reached.
     */
    public static <T> int layout(
        T root,
        Function<T, List<T>> childrenOf,
        ToIntFunction<T> widthOf,
        int horizontalGap,
        int verticalSpacing,
        PositionConsumer<T> consumer
    ) {
        if (root == null) {
            return 0;
        }
        Box<T> rootBox = build(root, null, 0, childrenOf, widthOf);
        firstWalk(rootBox, horizontalGap);
        double[] minLeft = {Double.POSITIVE_INFINITY};
        findMinLeft(rootBox, 0.0, minLeft);
        double shiftX = Double.isFinite(minLeft[0]) ? -minLeft[0] : 0.0;
        int[] maxDepth = {0};
        secondWalk(rootBox, shiftX, 0, verticalSpacing, maxDepth, consumer);
        return maxDepth[0];
    }

    private static <T> Box<T> build(
        T node,
        Box<T> parent,
        int number,
        Function<T, List<T>> childrenOf,
        ToIntFunction<T> widthOf
    ) {
        Box<T> box = new Box<>(node, parent, number, Math.max(1, widthOf.applyAsInt(node)));
        List<T> children = childrenOf.apply(node);
        Box<T> prev = null;
        for (int i = 0; i < children.size(); i++) {
            Box<T> child = build(children.get(i), box, i, childrenOf, widthOf);
            child.leftSibling = prev;
            box.children.add(child);
            prev = child;
        }
        return box;
    }

    private static <T> double minSeparation(Box<T> left, Box<T> right, int gap) {
        return (left.width + right.width) * 0.5 + gap;
    }

    private static <T> void firstWalk(Box<T> v, int gap) {
        if (v.children.isEmpty()) {
            v.prelim = v.leftSibling != null
                ? v.leftSibling.prelim + minSeparation(v.leftSibling, v, gap)
                : 0.0;
            return;
        }
        Box<T> defaultAncestor = v.children.get(0);
        for (Box<T> w : v.children) {
            firstWalk(w, gap);
            defaultAncestor = apportion(w, defaultAncestor, gap);
        }
        executeShifts(v);
        double midpoint = (v.children.get(0).prelim + v.children.get(v.children.size() - 1).prelim) * 0.5;
        if (v.leftSibling != null) {
            v.prelim = v.leftSibling.prelim + minSeparation(v.leftSibling, v, gap);
            v.mod = v.prelim - midpoint;
        } else {
            v.prelim = midpoint;
        }
    }

    private static <T> Box<T> apportion(Box<T> v, Box<T> defaultAncestor, int gap) {
        Box<T> w = v.leftSibling;
        if (w == null) {
            return defaultAncestor;
        }
        Box<T> vir = v;
        Box<T> vor = v;
        Box<T> vil = w;
        Box<T> vol = v.firstSibling();
        double sir = v.mod;
        double sor = v.mod;
        double sil = vil.mod;
        double sol = vol.mod;

        while (nextRight(vil) != null && nextLeft(vir) != null) {
            vil = nextRight(vil);
            vir = nextLeft(vir);
            vol = nextLeft(vol);
            vor = nextRight(vor);
            vor.ancestor = v;
            double shift = (vil.prelim + sil) - (vir.prelim + sir) + minSeparation(vil, vir, gap);
            if (shift > 0.0) {
                moveSubtree(ancestor(vil, v, defaultAncestor), v, shift);
                sir += shift;
                sor += shift;
            }
            sil += vil.mod;
            sir += vir.mod;
            sol += vol.mod;
            sor += vor.mod;
        }
        if (nextRight(vil) != null && nextRight(vor) == null) {
            vor.thread = nextRight(vil);
            vor.mod += sil - sor;
        }
        if (nextLeft(vir) != null && nextLeft(vol) == null) {
            vol.thread = nextLeft(vir);
            vol.mod += sir - sol;
            defaultAncestor = v;
        }
        return defaultAncestor;
    }

    private static <T> Box<T> nextLeft(Box<T> v) {
        return v.children.isEmpty() ? v.thread : v.children.get(0);
    }

    private static <T> Box<T> nextRight(Box<T> v) {
        return v.children.isEmpty() ? v.thread : v.children.get(v.children.size() - 1);
    }

    private static <T> void moveSubtree(Box<T> wl, Box<T> wr, double shift) {
        int subtrees = wr.number - wl.number;
        if (subtrees <= 0) {
            return;
        }
        wr.change -= shift / subtrees;
        wr.shift += shift;
        wl.change += shift / subtrees;
        wr.prelim += shift;
        wr.mod += shift;
    }

    private static <T> void executeShifts(Box<T> v) {
        double shift = 0.0;
        double change = 0.0;
        for (int i = v.children.size() - 1; i >= 0; i--) {
            Box<T> w = v.children.get(i);
            w.prelim += shift;
            w.mod += shift;
            change += w.change;
            shift += w.shift + change;
        }
    }

    private static <T> Box<T> ancestor(Box<T> vil, Box<T> v, Box<T> defaultAncestor) {
        return vil.ancestor.parent == v.parent ? vil.ancestor : defaultAncestor;
    }

    private static <T> void findMinLeft(Box<T> v, double m, double[] minLeft) {
        double x = v.prelim + m;
        double leftEdge = x - v.width * 0.5;
        if (leftEdge < minLeft[0]) {
            minLeft[0] = leftEdge;
        }
        double childMod = m + v.mod;
        for (Box<T> child : v.children) {
            findMinLeft(child, childMod, minLeft);
        }
    }

    private static <T> void secondWalk(
        Box<T> v,
        double m,
        int depth,
        int verticalSpacing,
        int[] maxDepth,
        PositionConsumer<T> consumer
    ) {
        if (depth > maxDepth[0]) {
            maxDepth[0] = depth;
        }
        int x = (int) Math.round(v.prelim + m);
        int y = depth * verticalSpacing;
        consumer.accept(v.value, x, y, depth);
        double childMod = m + v.mod;
        for (Box<T> child : v.children) {
            secondWalk(child, childMod, depth + 1, verticalSpacing, maxDepth, consumer);
        }
    }
}
