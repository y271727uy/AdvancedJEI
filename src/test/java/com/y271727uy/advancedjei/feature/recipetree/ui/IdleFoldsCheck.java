package com.y271727uy.advancedjei.feature.recipetree.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Standalone check using the production fold, layout and merge passes. */
public final class IdleFoldsCheck {
    private static final class Node {
        final String key;
        final boolean needed;
        final List<Node> children;
        boolean open;
        int x, y;
        Node(String key, boolean needed, Node... children) {
            this.key = key;
            this.needed = needed;
            this.children = List.of(children);
        }
        boolean idle() {
            return !open && !children.isEmpty() && children.stream().noneMatch(c -> c.needed);
        }
        boolean same(Node o) {
            if (!key.equals(o.key) || children.size() != o.children.size()) return false;
            for (int i = 0; i < children.size(); i++) if (!children.get(i).same(o.children.get(i))) return false;
            return true;
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static Node hammer(boolean needed) {
        return new Node("hammer", true, new Node("ingot", needed, new Node("hot", needed)), new Node("stick", needed));
    }

    private static List<Node> shown(IdleFolds<Node> folds, Node n) {
        return folds.contains(n) ? List.of() : n.children;
    }

    private static List<Node> draw(Node root, IdleFolds<Node> folds, LocalTreeMerge<Node> merge) {
        var nodes = new ArrayList<Node>();
        RecipeTreeLayout.layout(root, n -> shown(folds, n), n -> n.children.isEmpty() ? 18 : 44, 10, 44,
            (n, x, y, depth) -> { n.x = x; n.y = y; nodes.add(n); });
        merge.collect(root, 162, n -> n.x, n -> shown(folds, n), n -> !n.children.isEmpty(),
            Node::same, (a, b) -> folds.covers(a, b, n -> shown(folds, n)));
        nodes.removeIf(merge::hidden);
        return nodes;
    }

    private static Node random(Random r, int depth, boolean needed) {
        if (depth == 0 || r.nextInt(5) == 0) return new Node("raw" + r.nextInt(2), needed);
        if (r.nextInt(3) == 0) {
            boolean inputs = needed && r.nextBoolean();
            return new Node("hammer", needed, new Node("ingot", inputs, new Node("hot", inputs)), new Node("stick", inputs));
        }
        var inputs = new Node[1 + r.nextInt(3)];
        for (int i = 0; i < inputs.length; i++) inputs[i] = random(r, depth - 1, needed);
        return new Node("step" + r.nextInt(2), needed, inputs);
    }

    public static void main(String[] args) {
        // A shared tool stays on the canvas. Only the inputs nobody has to make disappear.
        Node made = hammer(true), idle = hammer(false);
        Node root = new Node("root", true, new Node("a", true, made), new Node("b", true, idle));
        var folds = new IdleFolds<Node>();
        var merge = new LocalTreeMerge<Node>();
        check(folds.update(root, n -> n.children, Node::idle), "First fold is a change");
        check(!folds.update(root, n -> n.children, Node::idle), "Same folds need no layout");
        var drawn = draw(root, folds, merge);
        check(folds.contains(idle) && !drawn.contains(idle.children.get(0)), "Inputs of the idle hammer are folded");
        check(drawn.contains(made.children.get(0)), "Needed inputs stay");
        check(merge.members(made).equals(List.of(made, idle)) && merge.hidden(idle), "The idle copy joins the open one");
        check(merge.members(made.children.get(0)) == null, "Inputs of one open copy are not shared");
        var flipped = new Node("root", true, new Node("a", true, idle), new Node("b", true, made));
        folds.update(flipped, n -> n.children, Node::idle);
        drawn = draw(flipped, folds, merge);
        check(merge.members(made).equals(List.of(made, idle)) && merge.hidden(idle) && drawn.contains(made)
            && drawn.contains(made.children.get(0)), "The open copy leads although it comes second");
        Node more = hammer(true);
        var three = new Node("root", true, new Node("a", true, idle), new Node("b", true, made), new Node("c", true, more));
        folds.update(three, n -> n.children, Node::idle);
        draw(three, folds, merge);
        check(merge.members(made).size() == 3 && merge.members(made.children.get(0)).size() == 2, "Two open copies share inputs");
        // One copy lacks an inner branch, as when the first cut already leaves enough for the second.
        Node full = new Node("plate", true, hammer(true), new Node("raw", true));
        Node part = new Node("plate", true, hammer(false), new Node("raw", true));
        var nested = new Node("root", true, new Node("a", true, part), new Node("b", true, full));
        folds.update(nested, n -> n.children, Node::idle);
        drawn = draw(nested, folds, merge);
        check(merge.members(full).size() == 2 && merge.hidden(part) && drawn.contains(full.children.get(0).children.get(0)),
            "The fuller copy leads");
        folds.update(root, n -> n.children, Node::idle);
        idle.open = true;
        check(folds.update(root, n -> n.children, Node::idle) && !folds.contains(idle), "Opened by hand");
        // Opening shows one level. The ingot below keeps its own fold, which the needed copy still covers.
        drawn = draw(root, folds, merge);
        check(folds.contains(idle.children.get(0)) && merge.hidden(idle) && merge.members(made).size() == 2
            && merge.members(made.children.get(0)).size() == 2 && drawn.contains(made.children.get(0).children.get(0)),
            "Partly opened copies join the full one");
        idle.children.get(0).open = true;
        folds.update(root, n -> n.children, Node::idle);
        check(draw(root, folds, merge).size() == 7 && merge.members(made).size() == 2, "Equal shapes merge again");

        Random r = new Random(97);
        int before = 0, after = 0;
        for (int trial = 0; trial < 2000; trial++) {
            Node tree = new Node("root", true, random(r, 5, true), random(r, 5, true), random(r, 5, true));
            folds.clear();
            before += draw(tree, folds, merge).size();
            folds.update(tree, n -> n.children, Node::idle);
            var left = draw(tree, folds, merge);
            after += left.size();
            for (Node n : left) {
                if (merge.members(n) == null) continue;
                check(merge.members(n).get(0) == n, "The representative comes first");
                check(!folds.contains(n) || merge.members(n).stream().allMatch(folds::contains), "Open copies lead");
                for (Node copy : merge.members(n)) {
                    check(folds.covers(n, copy, c -> shown(folds, c)), "The representative hides inputs of a copy");
                }
            }
            // Every parent must lead to something on the canvas.
            for (Node n : left) for (Node child : shown(folds, n)) {
                check(left.contains(child) || left.contains(merge.representative(child)), "Lost input");
                if (!merge.incoming(child)) check(left.contains(child), "A leg without a junction ends nowhere");
            }
        }
        check(after < before, "Folding must shrink the canvas");
        System.out.printf("2000 random trees: %d nodes drawn, %d with idle inputs folded%n", before, after);
    }
}
