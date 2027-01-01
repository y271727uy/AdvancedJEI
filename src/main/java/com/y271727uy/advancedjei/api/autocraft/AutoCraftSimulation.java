package com.y271727uy.advancedjei.api.autocraft;

import net.minecraft.world.item.ItemStack;
import java.util.List;
import java.util.Objects;

/**
 * Immutable simulated result of a single craft on an {@link AutoCraftStation}, computed without
 * mutating inventory. All {@link ItemStack} accessors return defensive copies.
 */
public final class AutoCraftSimulation {
    private final ItemStack output;
    private final List<ItemStack> remainders;
    private final boolean batchable;
    private final boolean repeatable;

    private AutoCraftSimulation(ItemStack output, List<ItemStack> remainders, boolean batchable, boolean repeatable) {
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(remainders, "remainders");
        this.output = output.copy();
        this.remainders = remainders.stream()
            .filter(stack -> stack != null && !stack.isEmpty())
            .map(ItemStack::copy)
            .toList();
        this.batchable = batchable;
        this.repeatable = repeatable;
    }

    public static AutoCraftSimulation simple(ItemStack output, boolean batchable, boolean repeatable) {
        return new AutoCraftSimulation(output, List.of(), batchable, repeatable);
    }

    public static AutoCraftSimulation single(ItemStack output) {
        return new AutoCraftSimulation(output, List.of(), false, false);
    }

    public static AutoCraftSimulation of(ItemStack output, List<ItemStack> remainders, boolean batchable, boolean repeatable) {
        return new AutoCraftSimulation(output, remainders, batchable, repeatable);
    }

    /** Defensive copy of the expected output stack for one craft. */
    public ItemStack output() {
        return output.copy();
    }

    /** Unmodifiable list of defensive copies of non-empty remainder stacks returned after one craft. */
    public List<ItemStack> remainders() {
        return remainders.stream().map(ItemStack::copy).toList();
    }

    /** Whether consecutive identical crafts may be batched via {@link AutoCraftExecutor#maxBatchSize}. */
    public boolean batchable() {
        return batchable;
    }

    /** Whether identical inputs always yield the same output with no per-item state changes. */
    public boolean repeatable() {
        return repeatable;
    }
}
