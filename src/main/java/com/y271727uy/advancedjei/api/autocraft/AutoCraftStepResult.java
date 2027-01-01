package com.y271727uy.advancedjei.api.autocraft;

import org.jetbrains.annotations.Nullable;
import java.util.Objects;

/**
 * Outcome of one tick of {@link AutoCraftExecutor#execute}.
 */
public final class AutoCraftStepResult {
    private static final AutoCraftStepResult PENDING = new AutoCraftStepResult(0, null);

    private final int produced;
    private final @Nullable AutoCraftStopReason stopReason;

    private AutoCraftStepResult(int produced, @Nullable AutoCraftStopReason stopReason) {
        this.produced = produced;
        this.stopReason = stopReason;
    }

    /**
     * Reports that {@code itemCount} output items were crafted and handed to the player.
     */
    public static AutoCraftStepResult produced(int itemCount) {
        if (itemCount <= 0) {
            throw new IllegalArgumentException("produced itemCount must be > 0, got " + itemCount);
        }
        return new AutoCraftStepResult(itemCount, null);
    }

    /**
     * Reports that a timed machine is still processing and should be polled again next tick.
     */
    public static AutoCraftStepResult pending() {
        return PENDING;
    }

    /**
     * Aborts the automatic crafting task with the given reason.
     */
    public static AutoCraftStepResult stop(AutoCraftStopReason reason) {
        return new AutoCraftStepResult(0, Objects.requireNonNull(reason, "reason"));
    }

    public boolean isPending() {
        return produced == 0 && stopReason == null;
    }

    public boolean isStop() {
        return stopReason != null;
    }

    public int producedCount() {
        return produced;
    }

    public @Nullable AutoCraftStopReason stopReason() {
        return stopReason;
    }
}
