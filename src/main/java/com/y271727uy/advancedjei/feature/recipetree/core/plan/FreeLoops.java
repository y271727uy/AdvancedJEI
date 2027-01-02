package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Materials which can be turned into each other one for one without anything else, such as the states of a part that has
 * to be reset after every use. For the amounts they are all taken as the same material, which spares the solver from
 * finding out how often to go round. That allows for more than is possible if some of the turns only come with a use, so
 * nothing is missing by mistake, but whoever uses a plan has to check whether there is a {@link #path}.
 */
final class FreeLoops<R> {
    record Conversion<R>(int from, int to, R recipe) {}

    private static final int[] NONE = {};

    // One member of each group stands for all of them. -1 if it is in none.
    private final int[] first;
    private final Map<Integer, int[]> members = new HashMap<>();
    private final List<Conversion<R>> conversions;
    // Which conversions begin with a material, those from starts[material] on.
    private final int[] starts;
    private final int[] begin;
    private final Map<Long, List<Conversion<R>>> paths = new HashMap<>();

    /** {@code uses} are recipes that hand back {@code to} for {@code from} besides what they make. */
    FreeLoops(int materials, List<Conversion<R>> all, List<Conversion<R>> uses) {
        conversions = all;
        first = new int[materials];
        Arrays.fill(first, -1);
        starts = new int[materials + 1];
        for (var each : all) starts[each.from() + 1]++;
        for (int i = 0; i < materials; i++) starts[i + 1] += starts[i];
        int[] next = starts.clone();
        begin = new int[all.size()];
        for (int i = 0; i < begin.length; i++) begin[next[all.get(i).from()]++] = i;
        // Which material follows which, with the uses that can be undone.
        int[] from = new int[all.size() + uses.size()], to = new int[from.length];
        int count = 0;
        for (var each : all) {
            from[count] = each.from();
            to[count++] = each.to();
        }
        for (var use : uses) if (path(use.to(), use.from()) != null) {
            from[count] = use.from();
            to[count++] = use.to();
        }
        group(from, to, count);
    }

    /** Finds what leads back to itself, by Tarjan's algorithm with a path of its own instead of recursion. */
    private void group(int[] from, int[] to, int count) {
        int size = first.length;
        int[] last = new int[size], other = new int[count];
        Arrays.fill(last, -1);
        for (int i = count - 1; i >= 0; i--) {
            other[i] = last[from[i]];
            last[from[i]] = i;
        }
        int[] seen = new int[size], low = new int[size], path = new int[size], open = new int[size];
        boolean[] done = new boolean[size];
        int time = 0, opened = 0;
        for (int start = 0; start < size; start++) if (last[start] >= 0 && seen[start] == 0) {
            int depth = 0;
            path[0] = open[opened++] = start;
            seen[start] = low[start] = ++time;
            while (depth >= 0) {
                int at = path[depth], edge = last[at];
                if (edge >= 0) {
                    last[at] = other[edge];
                    int next = to[edge];
                    if (seen[next] == 0) {
                        seen[next] = low[next] = ++time;
                        path[++depth] = open[opened++] = next;
                    } else if (!done[next]) low[at] = Math.min(low[at], seen[next]);
                    continue;
                }
                if (--depth >= 0) low[path[depth]] = Math.min(low[path[depth]], low[at]);
                if (low[at] < seen[at]) continue;
                int end = opened;
                do done[open[--opened]] = true; while (open[opened] != at);
                if (end - opened < 2) continue;
                int[] group = Arrays.copyOfRange(open, opened, end);
                Arrays.sort(group);
                for (int member : group) first[member] = group[0];
                members.put(group[0], group);
            }
        }
    }

    boolean isEmpty() { return members.isEmpty(); }

    boolean contains(int material) { return material < first.length && first[material] >= 0; }

    /** What stands for this material: itself unless it is in a group. */
    int of(int material) { return contains(material) ? first[material] : material; }

    /** Everything in the same group as this material, or nothing if it is in none. */
    int[] members(int material) { return contains(material) ? members.get(first[material]) : NONE; }

    /** The shortest way from one material to another by conversions alone, or null. */
    List<Conversion<R>> path(int from, int to) {
        long key = (long) from << 32 | to;
        if (!paths.containsKey(key)) paths.put(key, search(from, to));
        return paths.get(key);
    }

    private List<Conversion<R>> search(int from, int to) {
        if (from == to) return List.of();
        int[] came = new int[first.length], queue = new int[first.length];
        Arrays.fill(came, -1);
        int tail = 1;
        queue[0] = from;
        for (int head = 0; came[to] < 0; head++) {
            if (head == tail) return null;
            for (int i = starts[queue[head]]; i < starts[queue[head] + 1]; i++) {
                int next = conversions.get(begin[i]).to();
                if (next == from || came[next] >= 0) continue;
                came[next] = begin[i];
                queue[tail++] = next;
            }
        }
        var path = new ArrayDeque<Conversion<R>>();
        for (int at = to; at != from; at = path.getFirst().from()) path.addFirst(conversions.get(came[at]));
        return List.copyOf(path);
    }
}
