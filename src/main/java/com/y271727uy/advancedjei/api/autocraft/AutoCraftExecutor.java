package com.y271727uy.advancedjei.api.autocraft;

import net.minecraft.world.inventory.AbstractContainerMenu;

/**
 * Per-task server-side executor created by {@link AutoCraftStation#createExecutor}.
 * <p>
 * Instant stations may return a stateless singleton; timed machines should return a fresh
 * stateful instance to track in-progress ticks and timeouts.
 */
@FunctionalInterface
public interface AutoCraftExecutor<M extends AbstractContainerMenu> {
    /**
     * Maximum number of consecutive crafts of {@code operation} to execute in one {@link #execute} call.
     * Defaults to {@code 1}. Override for instant stations that support batched execution (e.g., via {@code QUICK_MOVE}).
     */
    default int maxBatchSize(AutoCraftContext context, M menu, AutoCraftOperation operation) {
        return 1;
    }

    /**
     * Executes up to {@code count} crafts of {@code operation} on {@code menu}.
     * For timed machines, return {@link AutoCraftStepResult#pending()} while waiting for the machine
     * to finish, and {@link AutoCraftStepResult#produced(int)} once the result is taken.
     */
    AutoCraftStepResult execute(AutoCraftContext context, M menu, AutoCraftOperation operation, int count);
}
