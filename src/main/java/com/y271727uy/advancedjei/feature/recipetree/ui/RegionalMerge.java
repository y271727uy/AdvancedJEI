package com.y271727uy.advancedjei.feature.recipetree.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Pure layout pass. Node indices refer to the local view in preorder, never to live game objects. */
final class RegionalMerge {
    record Node(int parent, int x, int y, int width, String ingredient, String recipe,
                boolean expanded, int copies, boolean eligible) {}
    record Line(int owner, int x, int y, int width, int height) {}
    record Link(int target, int source, List<Line> lines) {}
    record Plan(List<Link> links, boolean limited) {}
    record Settings(int distance, int levels, int parents) {}
    private record Key(String ingredient, String recipe, boolean expanded, List<Integer> children) {}
    private record Bucket(int shape, int column) {}
    private record Obstacle(int owner, int left, int top, int right, int bottom, boolean wire) {}

    private static final int CELL_SHIFT = 6;
    // Four pixels above the top border, below the local junction at y - 17.
    static final int TRIM = 4;
    private static final int PORT = 11 + TRIM;
    private static final int CANDIDATES = 32;
    private final List<Node> nodes;
    private final Settings settings;
    private final BooleanSupplier cancelled;
    private final int[] end;
    private final int[] shape;
    private final boolean[] taken;
    private final Map<Long, List<Obstacle>> grid = new HashMap<>();
    private final Map<Bucket, List<Integer>> nearby = new HashMap<>();
    private int remaining;
    private final long started = System.nanoTime();

    private RegionalMerge(List<Node> nodes, Settings settings, BooleanSupplier cancelled, int budget) {
        this.nodes = nodes;
        this.settings = settings;
        this.cancelled = cancelled;
        remaining = budget;
        end = new int[nodes.size()];
        shape = new int[nodes.size()];
        taken = new boolean[nodes.size()];
    }

    static Plan solve(List<Node> nodes, List<Line> lines, Settings settings, BooleanSupplier cancelled, int budget) {
        try {
            return new RegionalMerge(nodes, settings, cancelled, budget).plan(lines);
        } catch (Limit exhausted) {
            // No partial geometry escapes. The caller still has the complete local view.
            return new Plan(List.of(), true);
        }
    }

    private static final class Limit extends RuntimeException {}

    private void step() {
        if (--remaining < 0) throw new Limit();
        if ((remaining & 255) == 0) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            if (System.nanoTime() - started > 120_000_000L) throw new Limit();
        }
    }

    private Plan plan(List<Line> lines) {
        if (cancelled.getAsBoolean()) throw new CancellationException();
        var intern = new HashMap<Key, Integer>();
        var order = new ArrayList<Integer>();
        // Equal child IDs give an exact structural key without recursive string concatenation.
        // Never absorb an independent local junction partway through a subtree.
        for (int i = nodes.size() - 1; i >= 0; i--) {
            step();
            Node n = nodes.get(i);
            boolean valid = n.eligible;
            var ids = new ArrayList<Integer>();
            int j = i + 1;
            while (j < nodes.size() && nodes.get(j).parent == i) {
                valid &= shape[j] != 0 && nodes.get(j).copies == n.copies;
                ids.add(shape[j]);
                j = end[j];
            }
            end[i] = j;
            if (!valid) continue;
            shape[i] = intern.computeIfAbsent(new Key(n.ingredient, n.recipe, n.expanded, ids), k -> intern.size() + 1);
            if (i == 0 || nodes.get(n.parent).copies > 1 || n.copies >= settings.parents) continue;
            order.add(i);
            nearby.computeIfAbsent(new Bucket(shape[i], n.x / settings.distance), k -> new ArrayList<>()).add(i);
        }
        // Prefer complete production chains over their leaves, then keep the deepest copy.
        order.sort(Comparator.<Integer>comparingInt(i -> i - end[i]).thenComparingInt(i -> -nodes.get(i).y));
        for (int i = 0; i < nodes.size(); i++) {
            Node n = nodes.get(i);
            index(new Obstacle(i, n.x - n.width / 2 - 3, n.y - 13, n.x + n.width / 2 + 3, n.y + 15, false));
        }
        for (var line : lines) indexWire(line, line.owner);
        var links = new ArrayList<Link>();
        for (int anchor : order) {
            step();
            if (taken[anchor]) continue;
            Node a = nodes.get(anchor);
            int copies = a.copies, left = a.x, right = a.x;
            var options = candidates(anchor);
            for (int source : options) {
                Node b = nodes.get(source);
                if (copies + b.copies > settings.parents
                    || Math.max(right, b.x) - Math.min(left, b.x) > settings.distance) continue;
                List<Line> path = route(anchor, source);
                if (path == null) continue;
                links.add(new Link(anchor, source, path));
                Arrays.fill(taken, anchor, end[anchor], true);
                Arrays.fill(taken, source, end[source], true);
                copies += b.copies;
                left = Math.min(left, b.x);
                right = Math.max(right, b.x);
                for (Line part : path) indexWire(part, -anchor - 1);
                if (copies >= settings.parents) break;
            }
        }
        return new Plan(List.copyOf(links), false);
    }

    private List<Integer> candidates(int anchor) {
        Node a = nodes.get(anchor);
        int column = a.x / settings.distance;
        var options = new ArrayList<Integer>();
        for (int c = column - 1; c <= column + 1; c++) {
            var bucket = nearby.get(new Bucket(shape[anchor], c));
            if (options.size() >= CANDIDATES) break;
            if (bucket == null) continue;
            for (int i : bucket) {
                step();
                Node b = nodes.get(i);
                if (taken[i] || i == anchor || b.parent == a.parent || b.y > a.y
                    || a.y - b.y > settings.levels || Math.abs(a.x - b.x) > settings.distance) continue;
                options.add(i);
                if (options.size() >= CANDIDATES) break;
            }
        }
        options.sort(Comparator.comparingInt(i -> {
            Node b = nodes.get(i);
            int common = nodes.get(a.parent).parent == nodes.get(b.parent).parent ? 0 : settings.distance;
            return common + Math.abs(a.x - b.x) + a.y - b.y;
        }));
        return options;
    }

    private static long cell(int x, int y) {
        return ((long) x << 32) ^ (y & 0xFFFFFFFFL);
    }

    private void indexWire(Line l, int owner) {
        index(new Obstacle(owner, l.x, l.y, l.x + l.width - 1, l.y + l.height - 1, true));
    }

    private void index(Obstacle o) {
        for (int x = o.left >> CELL_SHIFT; x <= o.right >> CELL_SHIFT; x++) {
            for (int y = o.top >> CELL_SHIFT; y <= o.bottom >> CELL_SHIFT; y++) {
                step();
                grid.computeIfAbsent(cell(x, y), k -> new ArrayList<>()).add(o);
            }
        }
    }

    private boolean clear(int anchor, int source, Line l) {
        int left = l.x - 1, right = l.x + l.width, top = l.y - 1, bottom = l.y + l.height;
        for (int x = left >> CELL_SHIFT; x <= right >> CELL_SHIFT; x++) {
            for (int y = top >> CELL_SHIFT; y <= bottom >> CELL_SHIFT; y++) {
                var cell = grid.get(cell(x, y));
                if (cell == null) continue;
                for (var o : cell) {
                    step();
                    if (o.left > right || o.right < left || o.top > bottom || o.bottom < top) continue;
                    // The source subtree disappears. Its incoming local junction above
                    // the port remains, as do the original stems into both endpoints.
                    if (o.owner >= source && o.owner < end[source] &&
                        (o.owner != source || !o.wire || o.top >= nodes.get(source).y)) continue;
                    if (o.wire && o.left == o.right &&
                        (isStem(o, nodes.get(source)) || isStem(o, nodes.get(anchor)))) continue;
                    // Only the final horizontal bus may be shared by routes to this target.
                    if (o.owner == -anchor - 1 && o.top == nodes.get(anchor).y - PORT && o.bottom == o.top) continue;
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isStem(Obstacle o, Node n) {
        return o.left == n.x && o.bottom == n.y - 11;
    }

    private List<Line> route(int anchor, int source) {
        Node a = nodes.get(anchor), b = nodes.get(source);
        int start = b.y - PORT, finish = a.y - PORT;
        // The first attempt extends the existing input leg. Alternate lanes only
        // use space inside the removed copy's width and never move upwards.
        for (int offset : new int[]{0, -8, 8, -16, 16, -24, 24}) {
            if (start == finish && offset != 0) break;
            int lane = b.x + offset;
            if (Math.abs(offset) > b.width / 2 + 3 || Math.abs(a.x - lane) > settings.distance) continue;
            var parts = new ArrayList<Line>(4);
            int bend = offset == 0 ? start : b.y;
            if (offset != 0) {
                parts.add(new Line(anchor, b.x, start, 1, bend - start + 1));
                parts.add(new Line(anchor, Math.min(b.x, lane), bend, Math.abs(offset) + 1, 1));
            }
            if (bend < finish) parts.add(new Line(anchor, lane, bend, 1, finish - bend + 1));
            if (lane != a.x) parts.add(new Line(anchor, Math.min(lane, a.x), finish, Math.abs(lane - a.x) + 1, 1));
            boolean allowed = !parts.isEmpty();
            for (Line part : parts) {
                if (!clear(anchor, source, part)) {
                    allowed = false;
                    break;
                }
            }
            if (allowed) return List.copyOf(parts);
        }
        return null;
    }
}
