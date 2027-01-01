package com.y271727uy.advancedjei.feature.recipetree.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/** Capture visible geometry on the client thread. Indices are in pre-order. */
record TreeShape(int width, List<TreeShape> children) {
    static <T> TreeShape capture(T node, List<T> order, Function<T, List<T>> childrenOf, ToIntFunction<T> widthOf) {
        order.add(node);
        var visible = childrenOf.apply(node);
        List<TreeShape> children = new ArrayList<>(visible.size());
        for (T child : visible) children.add(capture(child, order, childrenOf, widthOf));
        return new TreeShape(widthOf.applyAsInt(node), List.copyOf(children));
    }

    record Position(int x, int y) {}
    record Result(int depth, List<Position> positions) {}

    Result layout(int gap, int spacing, BooleanSupplier cancelled) {
        List<Position> positions = new ArrayList<>();
        int depth = RecipeTreeLayout.layout(this, node -> {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            return node.children;
        }, TreeShape::width, gap, spacing, (node, x, y, level) -> {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            positions.add(new Position(x, y));
        });
        return new Result(depth, List.copyOf(positions));
    }
}
