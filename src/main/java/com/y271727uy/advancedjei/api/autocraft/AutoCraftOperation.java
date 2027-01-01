package com.y271727uy.advancedjei.api.autocraft;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import org.jetbrains.annotations.ApiStatus;
import java.util.List;

/**
 * Immutable read-only view of a planned crafting operation handed to an {@link AutoCraftExecutor}.
 * All {@link ItemStack} accessors return defensive copies so mutating them never corrupts planner state.
 */
@ApiStatus.NonExtendable
public interface AutoCraftOperation {
    /** The server-side recipe to execute. */
    Recipe<?> recipe();

    /** Number of non-empty input stacks in this operation. */
    int inputCount();

    /** Defensive copy of the {@code index}-th input stack. */
    ItemStack input(int index);

    /** Unmodifiable list of defensive copies of all input stacks, in order. */
    List<ItemStack> inputs();

    /** Defensive copy of the expected output stack for a single craft. */
    ItemStack output();

    /** Whether the planner marked this operation safe for multi-craft batching. */
    boolean batchable();

    /** Number of identical consecutive crafts merged into this operation ({@code >= 1}). */
    long remainingTimes();
}
