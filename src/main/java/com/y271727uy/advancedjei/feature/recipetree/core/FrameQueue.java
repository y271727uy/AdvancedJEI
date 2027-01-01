package com.y271727uy.advancedjei.feature.recipetree.core;

import java.util.ArrayDeque;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Client-thread FIFO. Only the head can run, and its draft is created after the previous commit. */
public final class FrameQueue<T, R> {
    public interface Job<R> {
        boolean obsolete();
        R advance(); // null while pending
        default boolean valid() { return true; }
    }

    private record Request<T, R>(T target, Supplier<? extends Job<R>> start, Consumer<R> finish, boolean editor) {}
    private final ArrayDeque<Request<T, R>> requests = new ArrayDeque<>();
    private Object level;
    private Job<R> running;

    void add(Object current, T target, Supplier<? extends Job<R>> start, Consumer<R> finish, boolean editor) {
        if (level != current) clear();
        if (current == null) return;
        level = current;
        requests.add(new Request<>(target, start, finish, editor));
    }

    void clear() {
        requests.clear();
        running = null;
        level = null;
    }

    boolean isEmpty() {
        return requests.isEmpty();
    }

    boolean contains(T target) {
        return target != null && requests.stream().anyMatch(request -> request.target == target);
    }

    void cancelEditor(T target) {
        var first = requests.peek();
        requests.removeIf(request -> request.editor && request.target == target);
        if (first != requests.peek()) running = null;
        if (requests.isEmpty()) level = null;
    }

    void advance(Object current, Predicate<T> live, Consumer<RuntimeException> report) {
        var request = requests.peek();
        if (request == null) return;
        if (level != current) {
            clear();
            return;
        }
        boolean active = request.target == null || live.test(request.target);
        R completed = null;
        try {
            if (active) {
                if (running == null) running = request.start.get();
                if (running != null && !running.obsolete()) {
                    completed = running.advance();
                    if (completed == null) return;
                    if (!running.valid()) completed = null;
                }
            }
        } catch (RuntimeException error) {
            report.accept(error);
            completed = null;
        }
        if (request != requests.peek()) return;
        requests.remove();
        running = null;
        if (requests.isEmpty()) level = null;
        if (active) request.finish.accept(completed);
    }
}
