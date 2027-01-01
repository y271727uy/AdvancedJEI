package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.advancedjei.feature.recipetree.core.tree.IdealBatch;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.IdealBatch.Step;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/** Run with Java 17 and Computatio. Queues give deterministic cancellation races. */
public final class TreeTaskCheck {
    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void cancelled(Runnable work) {
        try {
            work.run();
            throw new AssertionError("Calculation ignored cancellation");
        } catch (CancellationException expected) {
            // Expected at the next checkpoint.
        }
    }

    public static void main(String[] args) {
        var worker = new ArrayDeque<Runnable>();
        var client = new ArrayDeque<Runnable>();
        var results = new ArrayList<Integer>();
        var task = new TreeTask<Integer>();
        task.start(worker::add, client::add, stop -> 1, (n, error) -> results.add(n));
        worker.remove().run();
        task.start(worker::add, client::add, stop -> 2, (n, error) -> results.add(n));
        client.remove().run();
        require(task.pending() && results.isEmpty());
        worker.remove().run();
        client.remove().run();
        require(!task.pending() && results.equals(List.of(2)));
        task.start(worker::add, client::add, stop -> 3, (n, error) -> results.add(n));
        task.cancel();
        worker.remove().run();
        client.remove().run();
        require(!task.pending() && results.equals(List.of(2)));
        task.start(worker::add, client::add, stop -> {
            task.cancel();
            require(stop.getAsBoolean());
            return 4;
        }, (n, error) -> results.add(n));
        worker.remove().run();
        client.remove().run();
        require(!task.pending() && results.equals(List.of(2)));

        var order = new ArrayList<Integer>();
        var shape = TreeShape.capture(0, order, n -> switch (n) {
            case 0 -> List.of(1, 2);
            case 1 -> List.of(); // folded
            case 2 -> List.of(3, 4);
            default -> List.of();
        }, n -> 18);
        require(order.equals(List.of(0, 1, 2, 3, 4)));
        var layout = shape.layout(10, 44, () -> false);
        require(layout.depth() == 2 && layout.positions().size() == order.size());
        require(layout.positions().get(1).x() < layout.positions().get(2).x());
        require(layout.positions().get(4).y() == 88);
        cancelled(() -> shape.layout(10, 44, () -> true));

        // Two branches require 1/6 and 1/3 of the same recipe; the sum needs two batches.
        var plan = new IdealBatch(List.of(new Step("root", -1, 1, 1),
            new Step("part", 0, 1, 6), new Step("part", 0, 2, 6)));
        require(plan.solve(() -> false).longValue() == 2);
        cancelled(() -> plan.solve(() -> true));
        System.out.println("Task cancellation, stale completion, layout and batch checks passed");
    }
}
