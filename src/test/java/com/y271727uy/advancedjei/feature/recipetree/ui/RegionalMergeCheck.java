package com.y271727uy.advancedjei.feature.recipetree.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;

import com.y271727uy.advancedjei.feature.recipetree.ui.RegionalMerge.*;

public final class RegionalMergeCheck {
    private static final Settings NORMAL = new Settings(432, 176, 8);

    private static Node node(int parent, int x, int depth, String key) {
        return new Node(parent, x, depth * 44, key.startsWith("raw") ? 18 : 44,
            key, key.startsWith("raw") ? null : key, true, 1, true);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static List<Line> wires(List<Node> nodes) {
        var lines = new ArrayList<Line>();
        int[] left = new int[nodes.size()], right = new int[nodes.size()];
        java.util.Arrays.fill(left, Integer.MAX_VALUE);
        for (int i = 1; i < nodes.size(); i++) {
            Node n = nodes.get(i);
            int p = n.parent();
            left[p] = Math.min(left[p], n.x());
            right[p] = Math.max(right[p], n.x());
            lines.add(new Line(p, n.x(), n.y() - 22, 1, 12));
        }
        for (int i = 0; i < nodes.size(); i++) {
            if (left[i] == Integer.MAX_VALUE) continue;
            Node n = nodes.get(i);
            lines.add(new Line(i, n.x(), n.y() + 11, 1, 12));
            lines.add(new Line(i, left[i], n.y() + 22, right[i] - left[i] + 1, 1));
        }
        return lines;
    }

    private static Plan run(List<Node> nodes, List<Line> lines, Settings limits) {
        var result = RegionalMerge.solve(nodes, lines, limits, () -> false, 2_000_000);
        check(!result.limited(), "Unexpected fallback");
        return result;
    }

    private static boolean overlaps(Line a, Line b) {
        return a.x() < b.x() + b.width() && b.x() < a.x() + a.width()
            && a.y() < b.y() + b.height() && b.y() < a.y() + a.height();
    }

    public static void main(String[] args) {
        var nodes = List.of(node(-1, 110, 0, "root"), node(0, 40, 1, "titanium"),
            node(1, 40, 2, "rawHot"), node(0, 180, 1, "machine"), node(3, 180, 2, "tool"),
            node(4, 180, 3, "titanium"), node(5, 180, 4, "rawHot"));
        var lines = wires(nodes);
        var plan = run(nodes, lines, NORMAL);
        check(plan.links().size() == 1 && plan.links().get(0).target() == 5
            && plan.links().get(0).source() == 1, "Must share the whole titanium chain at depth 3");
        check(run(nodes, lines, new Settings(139, 176, 8)).links().isEmpty(), "Distance");
        check(run(nodes, lines, new Settings(432, 44, 8)).links().isEmpty(), "Depth");
        var leaves = new ArrayList<>(nodes);
        leaves.set(1, node(0, 40, 1, "otherMachine"));
        var singles = run(leaves, lines, NORMAL);
        check(singles.links().size() == 1 && singles.links().get(0).target() == 6,
            "Different producers may still share raw hot ingots");
        var groups = new ArrayList<Node>();
        for (int i = 0; i < nodes.size(); i++) {
            Node n = nodes.get(i);
            int copies = i == 1 || i == 2 || i == 5 || i == 6 ? 4 : 1;
            groups.add(new Node(n.parent(), n.x(), n.y(), n.width(), n.ingredient(), n.recipe(), true, copies, true));
        }
        check(run(groups, lines, NORMAL).links().size() == 1, "Two local groups should share");
        check(run(groups, lines, new Settings(432, 176, 7)).links().isEmpty(), "Group cap");
        var blocked = new ArrayList<>(lines);
        blocked.add(new Line(0, 110, 70, 1, 110));
        check(run(nodes, blocked, NORMAL).links().isEmpty(), "Crossing a vertical wire");
        var blockedNodes = new ArrayList<>(nodes);
        blockedNodes.set(2, new Node(1, 40, 88, 18, "rawHot", null, true, 1, false));
        check(run(blockedNodes, lines, NORMAL).links().isEmpty(), "Protected subtree");
        check(RegionalMerge.solve(nodes, lines, NORMAL, () -> false, 1).limited(), "Budget fallback");
        try {
            RegionalMerge.solve(nodes, lines, NORMAL, () -> true, 500);
            throw new AssertionError("Cancellation");
        } catch (CancellationException expected) { }

        Random random = new Random(731);
        int routed = 0;
        for (int trial = 0; trial < 500; trial++) {
            var forest = new ArrayList<Node>();
            forest.add(node(-1, 400, 0, "root"));
            for (int i = 0; i < 13; i++) {
                int depth = 2 + random.nextInt(6);
                int x = 40 + i * 60;
                int parent = 0;
                for (int j = 1; j < depth; j++) {
                    forest.add(node(parent, x, j, "path" + i + "." + j));
                    parent = forest.size() - 1;
                }
                forest.add(node(parent, x, depth, "raw" + random.nextInt(3)));
            }
            var wiring = wires(forest);
            var result = run(forest, wiring, NORMAL);
            var paths = new ArrayList<Line>();
            for (var link : result.links()) {
                routed++;
                Node a = forest.get(link.target()), b = forest.get(link.source());
                check(a.y() >= b.y() && a.y() - b.y() <= 176, "Bad levels");
                for (var part : link.lines()) {
                    for (int k = 0; k < forest.size(); k++) {
                        if (k == link.source()) continue;
                        Node n = forest.get(k);
                        check(!overlaps(part, new Line(k, n.x() - n.width() / 2, n.y() - 11, n.width(), 22)), "Node collision");
                    }
                    for (var wire : wiring) {
                        if (wire.width() == 1 && ((wire.x() == a.x() && wire.y() == a.y() - 22)
                            || (wire.x() == b.x() && wire.y() == b.y() - 22))) continue;
                        check(!overlaps(part, wire), "Original wire collision");
                    }
                    for (var previous : paths) {
                        if (previous.owner() != part.owner()) check(!overlaps(part, previous), "New wire collision");
                    }
                    paths.add(part);
                }
            }
        }
        check(routed > 1000, "Not enough routes");
        System.out.println("500 randomized layouts: " + routed + " routes checked");
        var large = new ArrayList<Node>();
        large.add(node(-1, 15000, 0, "root"));
        for (int i = 0; i < 512; i++) {
            int parent = 0, x = i * 60 + 30;
            int depth = i == 511 ? 9 : 6 + 4 * (i % 2);
            for (int j = 1; j < depth; j++) {
                large.add(node(parent, x, j, "path" + i + "." + j));
                parent = large.size() - 1;
            }
            large.add(node(parent, x, depth, "rawHot"));
        }
        check(large.size() == 4096, "size");
        var bigLines = wires(large);
        long[] times = new long[15];
        int fallbacks = 0, count = 0;
        for (int i = 0; i < times.length; i++) {
            long start = System.nanoTime();
            var pass = RegionalMerge.solve(large, bigLines, NORMAL, () -> false, 2_000_000);
            times[i] = System.nanoTime() - start;
            if (pass.limited()) fallbacks++;
            else count = pass.links().size();
        }
        java.util.Arrays.sort(times);
        check(count > 0, "no large layouts completed");
        System.out.printf("4096 nodes: %d routes, median %.2f ms, %d fallbacks in %d runs%n",
            count, times[7] / 1e6, fallbacks, times.length);
    }
}
