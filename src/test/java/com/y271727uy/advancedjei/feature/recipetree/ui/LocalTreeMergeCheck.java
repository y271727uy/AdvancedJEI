package com.y271727uy.advancedjei.feature.recipetree.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Standalone Java 17 check using the production layout and merge passes. */
public final class LocalTreeMergeCheck {
    private static final class Node {
        final int id;
        final List<Node> children = new ArrayList<>();
        int x;
        boolean cycle;
        Node(int id, Node... inputs) {
            this.id = id;
            children.addAll(List.of(inputs));
        }
        boolean same(Node other) {
            if (cycle || other.cycle || id != other.id || children.size() != other.children.size()) return false;
            for (int i = 0; i < children.size(); i++) {
                if (!children.get(i).same(other.children.get(i))) return false;
            }
            return true;
        }
    }

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError();
    }

    private static Node recipe() {
        return new Node(1, new Node(0), new Node(0));
    }

    private static LocalTreeMerge<Node> run(Node root, int range) {
        RecipeTreeLayout.layout(root, n -> n.children, n -> n.id == 0 ? 18 : 44,
            10, 44, (n, x, y, depth) -> n.x = x);
        var merge = new LocalTreeMerge<Node>();
        merge.collect(root, range, n -> n.x, n -> n.children, n -> n.id == 1, Node::same);
        return merge;
    }

    public static void main(String[] args) {
        Node a = recipe(), b = recipe();
        Node root = new Node(2, new Node(3, a), new Node(4, b));
        var m = run(root, 162);
        check(m.members(a).equals(List.of(a, b)) && m.hidden(b));
        check(m.representative(b.children.get(1)) == a.children.get(1));
        check(m.incoming(a) && m.incoming(b) && !m.incoming(a.children.get(0)));
        check(!run(root, b.x - a.x - 1).hidden(b));
        b.children.get(0).cycle = true;
        check(!run(root, 162).hidden(b));
        b.children.get(0).cycle = false;
        root.children.get(0).children.add(new Node(0));
        check(!run(root, 162).hidden(b));
        root.children.get(0).children.remove(1);
        root.children.add(1, new Node(0));
        check(run(root, 162).hidden(b));
        root.children.set(1, new Node(5, new Node(0)));
        check(!run(root, 162).hidden(b));
        root.children.remove(1);
        root.children.get(1).children.set(0, new Node(3, b));
        check(!run(root, 162).hidden(b));

        // GT cutter -> (engraver, coolant) -> phosphorus wafer -> (boule, water).
        Node waferA = recipe(), waferB = recipe();
        Node ram = new Node(3, new Node(4, waferA), new Node(0));
        Node ilc = new Node(5, new Node(6, waferB), new Node(0));
        Node circuit = new Node(2, ram, ilc);
        var wafers = run(circuit, 162);
        check(wafers.members(waferA).equals(List.of(waferA, waferB)));
        check(wafers.representative(waferB.children.get(1)) == waferA.children.get(1));
        check(!wafers.hidden(ram.children.get(1)) && !wafers.hidden(ilc.children.get(1)));
        check(!run(circuit, 1).hidden(waferB));
        ram.children.set(1, new Node(7, new Node(0)));
        check(!run(circuit, 162).hidden(waferB));
        Node siblingA = recipe(), siblingB = recipe();
        check(!run(new Node(2, siblingA, siblingB), 162).hidden(siblingB));

        // Two adjacent titanium hammers on the inner edges of wide parent rows.
        Node hammerA = new Node(1, recipe(), new Node(0));
        Node hammerB = new Node(1, recipe(), new Node(0));
        Node left = new Node(3), right = new Node(4, hammerB, new Node(0));
        for (int i = 0; i < 9; i++) left.children.add(new Node(0));
        left.children.add(hammerA);
        Node tools = new Node(2, left, right);
        var shared = run(tools, 162);
        check(right.x - left.x > 162 && hammerB.x - hammerA.x <= 162);
        check(shared.representative(hammerB) == hammerA);
        check(shared.representative(hammerB.children.get(0)) == hammerA.children.get(0));
        check(shared.representative(hammerB.children.get(1)) == hammerA.children.get(1));
        check(!run(tools, hammerB.x - hammerA.x - 1).hidden(hammerB));
        left.children.add(new Node(0));
        check(!run(tools, 162).hidden(hammerB));

        Node wide = new Node(2);
        for (int i = 0; i < 5; i++) wide.children.add(new Node(2, new Node(1)));
        var capped = run(wide, 1000);
        check(capped.members(wide.children.get(0).children.get(0)).size() == 4);
        check(!capped.hidden(wide.children.get(4).children.get(0)));

        Node aa = recipe(), bb = recipe(), cc = recipe(), dd = recipe();
        var pairs = run(new Node(2, new Node(3, aa), new Node(4, bb), new Node(0),
            new Node(5, cc), new Node(6, dd)), 65);
        check(pairs.hidden(bb) && pairs.hidden(dd));
        pairs.join(cc, aa, n -> n.children);
        check(pairs.members(cc).size() == 4 && pairs.representative(bb) == cc);
        check(pairs.representative(bb.children.get(0)) == cc.children.get(0));
        check(pairs.members(cc.children.get(1)).size() == 4);
        pairs.clear();
        check(!pairs.hidden(aa) && pairs.members(cc) == null);

        Random random = new Random(42);
        int merged = 0;
        for (int trial = 0; trial < 2000; trial++) {
            Node tree = new Node(2);
            for (int i = 0; i < 30; i++) {
                Node parent = new Node(2);
                for (int j = random.nextInt(5); j > 0; j--) {
                    parent.children.add(random.nextBoolean() ? recipe() : new Node(0));
                }
                tree.children.add(parent);
            }
            var plan = run(tree, 162);
            int lastPort = -1;
            for (var parent : tree.children) {
                for (var child : parent.children) {
                    if (plan.hidden(child)) continue;
                    check(child.x > lastPort);
                    lastPort = child.x;
                    var group = plan.members(child);
                    if (group == null) continue;
                    merged++;
                    check(group.size() <= 4);
                    lastPort = group.get(group.size() - 1).x;
                    check(lastPort - child.x <= 162);
                    for (int x = 1; x < group.size(); x++) check(plan.hidden(group.get(x)));
                }
            }
        }
        check(merged > 1000);
        System.out.println("2000 layouts passed, " + merged + " shared junctions");
    }
}
