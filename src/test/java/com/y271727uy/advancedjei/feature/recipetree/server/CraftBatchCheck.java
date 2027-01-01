package com.y271727uy.advancedjei.feature.recipetree.server;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.List;

public final class CraftBatchCheck {
    private static void check(int expected, List<String> steps, int slots, int space, int yieldCount) {
        int actual = CraftBatch.size(steps, steps.get(0)::equals, slots, space, yieldCount);
        if (actual != expected) throw new AssertionError(expected + " != " + actual);
    }

    private static void expect(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void worktables() {
        // First trace used one log. Each further log gives four planks and one table.
        int copies = CraftBatch.copies(23, 1, 4094, 2, new int[]{1}, new int[]{63});
        expect(copies == 23);
        var queue = new ArrayDeque<String>();
        for (int i = 0; i <= copies; i++) {
            queue.add("planks");
            queue.add("table");
        }
        int planks = CraftBatch.group(queue, "planks"::equals, "table"::equals, 64, 128, 4);
        expect(planks == 24);
        for (int i = 0; i < planks; i++) expect(queue.remove().equals("planks"));
        expect(queue.size() == 24 && CraftBatch.group(queue, "table"::equals, op -> false, 64, 64, 1) == 24);
    }

    public static void main(String[] args) {
        worktables();
        expect(CraftBatch.copies(100, 1, 4096, 2, new int[]{1}, new int[]{100}) == 63);
        expect(CraftBatch.copies(9, 4, 4096, 1, new int[]{1}, new int[]{100}) == 3);
        expect(CraftBatch.copies(20, 1, 4096, 1, new int[]{1, 4}, new int[]{20, 11}) == 2);
        expect(CraftBatch.copies(20, 1, 5, 2, new int[]{1}, new int[]{50}) == 2);
        expect(CraftBatch.copies(20, 1, 4096, 1, new int[]{-1}, new int[]{50}) == 0);
        var queue = new ArrayDeque<>(List.of("A", "B", "A", "producer", "A", "B"));
        expect(CraftBatch.group(queue, "A"::equals, "B"::equals, 64, 64, 1) == 2);
        expect(List.copyOf(queue).equals(List.of("A", "A", "B", "producer", "A", "B")));
        var limited = new ArrayDeque<>(List.of("A", "B", "A", "B", "A"));
        expect(CraftBatch.group(limited, "A"::equals, "B"::equals, 64, 8, 4) == 2);
        expect(List.copyOf(limited).equals(List.of("A", "A", "B", "B", "A")));
        var steps = Collections.nCopies(130, "oak");
        check(64, steps, 128, 1024, 1);
        check(64, steps.subList(64, 130), 64, 1024, 1);
        check(2, steps.subList(128, 130), 64, 1024, 1);
        check(2, List.of("oak", "oak", "birch", "oak"), 64, 64, 1);
        check(16, steps, 16, 1024, 1);
        check(3, steps, 64, 15, 4);
        check(1, steps, 64, 0, 4);
        check(1, steps, 1, 1024, 1);
    }
}
