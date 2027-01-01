package com.y271727uy.advancedjei.feature.recipetree.core;

import java.util.ArrayList;
import java.util.List;

public final class FrameQueueCheck {
    private static final class Draft implements FrameQueue.Job<Integer> {
        final int value;
        int frames;
        boolean stale, invalid;

        Draft(int value, int frames) {
            this.value = value;
            this.frames = frames;
        }

        public boolean obsolete() { return stale; }
        public boolean valid() { return !invalid; }
        public Integer advance() { return --frames == 0 ? value : null; }
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        var queue = new FrameQueue<Object, Integer>();
        Object world = new Object(), tree = new Object(), removed = new Object();
        var commits = new ArrayList<Integer>();
        var errors = new ArrayList<RuntimeException>();
        Runnable frame = () -> queue.advance(world, target -> target != removed, errors::add);
        queue.add(world, tree, () -> new Draft(1, 2), commits::add, true);
        queue.add(world, tree, () -> new Draft(commits.get(0) + 1, 1), commits::add, true);
        frame.run();
        check(commits.isEmpty() && queue.contains(tree));
        frame.run();
        check(commits.equals(List.of(1)));
        frame.run();
        check(commits.equals(List.of(1, 2)) && !queue.contains(tree));
        queue.add(world, tree, () -> new Draft(3, 2), commits::add, true);
        queue.add(world, null, () -> new Draft(4, 1), commits::add, false);
        frame.run();
        queue.cancelEditor(tree);
        frame.run();
        check(commits.equals(List.of(1, 2, 4)));
        queue.add(world, removed, () -> new Draft(5, 1), commits::add, false);
        frame.run();
        var draft = new Draft(6, 2);
        queue.add(world, tree, () -> draft, result -> check(result == null), false);
        frame.run();
        draft.stale = true;
        frame.run();
        check(draft.frames == 1 && !queue.contains(tree));
        var rejected = new Draft(7, 1);
        rejected.invalid = true;
        queue.add(world, tree, () -> rejected, result -> check(result == null), false);
        frame.run();
        queue.add(world, tree, () -> new Draft(8, 2), commits::add, false);
        frame.run();
        queue.advance(new Object(), t -> true, errors::add);
        check(!queue.contains(tree));
        queue.add(world, tree, () -> { throw new IllegalStateException(); }, result -> check(result == null), false);
        queue.add(world, null, () -> new Draft(9, 1), commits::add, false);
        frame.run();
        frame.run();
        check(errors.size() == 1 && commits.equals(List.of(1, 2, 4, 9)));
        System.out.println("Frame queue order, cancellation, stale drafts, world changes and recovery passed");
    }
}
