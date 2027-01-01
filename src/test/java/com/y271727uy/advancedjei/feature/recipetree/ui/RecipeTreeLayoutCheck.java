package com.y271727uy.advancedjei.feature.recipetree.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Exhaustive invariant verifier and compaction/performance benchmark for {@link RecipeTreeLayout}.
 */
public final class RecipeTreeLayoutCheck {
    private static final int RECIPE_WIDTH = 44;
    private static final int LEAF_WIDTH = 18;
    private static final int GAP = 10;
    private static final int OLD_X_SPACING = 54;
    private static final int Y_SPACING = 44;

    private static final class Node {
        final int id;
        final List<Node> children = new ArrayList<>();
        int width;
        int x;
        int y;
        int depth;

        Node(int id, int width) {
            this.id = id;
            this.width = width;
        }
    }

    private static Node randomTree(Random rng, int maxNodes, int maxDepth) {
        Node root = new Node(0, RECIPE_WIDTH);
        List<Node> frontier = new ArrayList<>();
        frontier.add(root);
        Map<Node, Integer> depths = new HashMap<>();
        depths.put(root, 0);
        int count = 1;
        while (!frontier.isEmpty() && count < maxNodes) {
            // Mix BFS/DFS growth to generate both wide, deep, and strongly asymmetric trees.
            int idx = rng.nextBoolean() ? frontier.size() - 1 : rng.nextInt(frontier.size());
            Node parent = frontier.remove(idx);
            int depth = depths.get(parent);
            if (depth >= maxDepth) continue;
            int branch = 1 + rng.nextInt(Math.min(6, maxNodes - count));
            parent.width = RECIPE_WIDTH;
            for (int i = 0; i < branch && count < maxNodes; i++) {
                boolean expand = depth + 1 < maxDepth && rng.nextInt(100) < 42;
                Node child = new Node(count++, expand ? RECIPE_WIDTH : LEAF_WIDTH);
                parent.children.add(child);
                depths.put(child, depth + 1);
                if (expand) frontier.add(child);
            }
        }
        // Nodes that ended up without children may still be recipe nodes (e.g. collapsed) or leaves.
        for (Node n : depths.keySet()) {
            if (n.children.isEmpty()) {
                n.width = rng.nextInt(5) == 0 ? RECIPE_WIDTH : LEAF_WIDTH;
            }
        }
        return root;
    }

    private static int naiveSpan(Node node, int[] nextLeaf) {
        if (node.children.isEmpty()) {
            return nextLeaf[0]++ * OLD_X_SPACING;
        }
        int first = Integer.MAX_VALUE;
        int last = Integer.MIN_VALUE;
        for (Node child : node.children) {
            int x = naiveSpan(child, nextLeaf);
            first = Math.min(first, x);
            last = Math.max(last, x);
        }
        return (first + last) / 2;
    }

    private static int naiveWidth(Node root) {
        int[] nextLeaf = {0};
        naiveSpan(root, nextLeaf);
        return Math.max(RECIPE_WIDTH, (nextLeaf[0] - 1) * OLD_X_SPACING + RECIPE_WIDTH);
    }

    private static int verifyTree(Node root) {
        List<Node> visited = new ArrayList<>();
        Map<Integer, List<Node>> byDepth = new HashMap<>();
        int maxDepth = RecipeTreeLayout.layout(
            root,
            n -> n.children,
            n -> n.width,
            GAP,
            Y_SPACING,
            (n, x, y, depth) -> {
                n.x = x;
                n.y = y;
                n.depth = depth;
                visited.add(n);
                byDepth.computeIfAbsent(depth, ignored -> new ArrayList<>()).add(n);
            }
        );

        int minLeft = Integer.MAX_VALUE;
        int maxRight = Integer.MIN_VALUE;
        int observedMaxDepth = 0;
        for (Node n : visited) {
            observedMaxDepth = Math.max(observedMaxDepth, n.depth);
            if (n.y != n.depth * Y_SPACING) {
                throw new AssertionError("Wrong y for node " + n.id);
            }
            minLeft = Math.min(minLeft, n.x - n.width / 2);
            maxRight = Math.max(maxRight, n.x + n.width / 2);
            if (!n.children.isEmpty()) {
                for (int i = 1; i < n.children.size(); i++) {
                    if (n.children.get(i).x <= n.children.get(i - 1).x) {
                        throw new AssertionError("Sibling order broken under node " + n.id);
                    }
                }
                double mid = (n.children.get(0).x + n.children.get(n.children.size() - 1).x) * 0.5;
                if (Math.abs(n.x - mid) > 1.01) {
                    throw new AssertionError("Parent " + n.id + " not centered: x=" + n.x + ", mid=" + mid);
                }
            }
        }
        if (maxDepth != observedMaxDepth) {
            throw new AssertionError("Reported maxDepth " + maxDepth + " != " + observedMaxDepth);
        }

        // Strict non-overlap invariant on every depth level.
        for (var entry : byDepth.entrySet()) {
            List<Node> row = entry.getValue();
            row.sort(Comparator.comparingInt(n -> n.x));
            for (int i = 1; i < row.size(); i++) {
                Node left = row.get(i - 1);
                Node right = row.get(i);
                int leftRightEdge = left.x + left.width / 2;
                int rightLeftEdge = right.x - right.width / 2;
                int actualGap = rightLeftEdge - leftRightEdge;
                if (actualGap < GAP - 1) {
                    throw new AssertionError("Overlap at depth " + entry.getKey()
                        + ": left=" + left.id + "(x=" + left.x + ",w=" + left.width + ")"
                        + ", right=" + right.id + "(x=" + right.x + ",w=" + right.width + ")"
                        + ", gap=" + actualGap);
                }
            }
        }
        return Math.max(0, maxRight - minLeft);
    }

    public static void main(String[] args) {
        Random rng = new Random(202603L);
        long totalNaive = 0;
        long totalCompact = 0;
        int trees = 1000;
        for (int t = 0; t < trees; t++) {
            int maxNodes = 8 + rng.nextInt(376);
            int maxDepth = 2 + rng.nextInt(11);
            Node root = randomTree(rng, maxNodes, maxDepth);
            totalCompact += verifyTree(root);
            totalNaive += naiveWidth(root);
        }

        // Exactly 4096 nodes spanning 32 edges, independent of random termination.
        Node maxTree = new Node(0, RECIPE_WIDTH);
        Node tail = maxTree;
        for (int i = 1; i <= 20; i++) {
            Node next = new Node(i, RECIPE_WIDTH);
            tail.children.add(next);
            tail = next;
        }
        List<Node> binary = new ArrayList<>();
        binary.add(tail);
        for (int i = 21; i < 4096; i++) {
            Node parent = binary.get((i - 21) / 2);
            parent.width = RECIPE_WIDTH;
            Node child = new Node(i, LEAF_WIDTH);
            parent.children.add(child);
            binary.add(child);
        }
        for (int i = 0; i < 200; i++) verifyTree(maxTree);
        long start = System.nanoTime();
        int runs = 500;
        for (int i = 0; i < runs; i++) {
            RecipeTreeLayout.layout(maxTree, n -> n.children, n -> n.width, GAP, Y_SPACING, (n, x, y, d) -> {
                n.x = x;
                n.y = y;
            });
        }
        double avgMicros = (System.nanoTime() - start) / (runs * 1000.0);
        double reduction = 100.0 * (1.0 - (double) totalCompact / totalNaive);
        System.out.printf("RecipeTreeLayout OK (%d random trees): width reduced by %.1f%%, 4096-node layout = %.1f us%n",
            trees, reduction, avgMicros);
    }
}
