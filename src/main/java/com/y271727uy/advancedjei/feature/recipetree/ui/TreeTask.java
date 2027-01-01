package com.y271727uy.advancedjei.feature.recipetree.ui;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** One outstanding calculation. Cancellation also discards results already queued on the client. */
final class TreeTask<T> {
    private CompletableFuture<T> current;

    boolean pending() {
        return current != null;
    }

    void cancel() {
        var old = current;
        current = null;
        if (old != null) old.cancel(false);
    }

    void start(Executor worker, Executor client, Function<BooleanSupplier, T> calculate, BiConsumer<T, Throwable> finish) {
        cancel();
        var job = new CompletableFuture<T>();
        current = job;
        job.whenComplete((result, error) -> client.execute(() -> {
            if (current != job) return;
            current = null;
            finish.accept(result, error);
        }));
        job.completeAsync(() -> calculate.apply(job::isCancelled), worker);
    }
}
