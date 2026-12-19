package com.y271727uy.advancedjei.feature.recipetree.server;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Predicate;

final class CraftBatch {
    static final int MAX_SIZE = 64;

    // Additional copies of a fully consumed, repeatable recipe chain.
    static int copies(int remaining, int yieldCount, int freeOperations, int length,
                      int[] consumed, int[] available) {
        int copies = Math.min((remaining + yieldCount - 1) / yieldCount,
            Math.min(MAX_SIZE - 1, freeOperations / length));
        boolean usesMaterials = false;
        for (int i = 0; i < consumed.length; i++) {
            if (consumed[i] < 0) return 0;
            if (consumed[i] == 0) continue;
            usesMaterials = true;
            copies = Math.min(copies, available[i] / consumed[i]);
        }
        return usesMaterials ? copies : 0;
    }

    // Keep the work bounded even for long, unrelated chains. A skipped operation
    // must not produce any input of the batch being moved ahead of it.
    static <T> int group(Deque<T> queue, Predicate<T> compatible, Predicate<T> canCross,
                         int inputLimit, int outputSpace, int outputPerCraft) {
        int limit = Math.min(MAX_SIZE, Math.min(inputLimit, outputSpace / outputPerCraft));
        if (limit <= 1) return 1;
        var skipped = new ArrayDeque<T>();
        var selected = new ArrayDeque<T>();
        int window = Math.min(queue.size(), MAX_SIZE * 4);
        while (window-- > 0 && selected.size() < limit) {
            T next = queue.getFirst();
            if (compatible.test(next)) selected.addLast(queue.removeFirst());
            else if (canCross.test(next)) skipped.addLast(queue.removeFirst());
            else break;
        }
        int count = selected.size();
        while (!skipped.isEmpty()) queue.addFirst(skipped.removeLast());
        while (!selected.isEmpty()) queue.addFirst(selected.removeLast());
        return Math.max(1, count);
    }

    static <T> int size(Iterable<T> operations, Predicate<T> compatible,
                        int inputLimit, int outputSpace, int outputPerCraft) {
        int limit = Math.min(MAX_SIZE, Math.min(inputLimit, outputSpace / outputPerCraft));
        int count = 0;
        for (T op : operations) {
            if (count >= limit || !compatible.test(op)) break;
            count++;
        }
        return Math.max(1, count);
    }
}
