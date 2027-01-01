package com.y271727uy.advancedjei.api.autocraft;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.ApiStatus;

/**
 * Server-side utilities passed to {@link AutoCraftExecutor} implementations so external mods
 * can safely withdraw materials, verify space, take outputs, and compute batch sizes without
 * touching AdvancedJEI internals.
 */
@ApiStatus.NonExtendable
public interface AutoCraftContext {
    /** The player executing this automatic crafting task. */
    ServerPlayer player();

    /** The server level of {@link #player()}. */
    ServerLevel level();

    /**
     * Withdraws {@code count} items matching {@code wanted} (item + NBT) from usable player/storage
     * sources and inserts them into {@code target}. Rolls back withdrawn items on failure.
     */
    boolean insert(Slot target, ItemStack wanted, int count);

    /** Convenience overload for {@code insert(target, wanted, 1)}. */
    default boolean insertOne(Slot target, ItemStack wanted) {
        return insert(target, wanted, 1);
    }

    /**
     * Safely picks up {@code expected} from {@code result} via a normal {@code PICKUP} click and
     * places it into the player's inventory.
     */
    AutoCraftStepResult takeResult(Slot result, ItemStack expected);

    /**
     * Returns any remaining item in {@code slot} back to the player's inventory.
     * Call in a {@code finally} block after attempting to fill machine/grid slots.
     */
    void returnSlot(Slot slot);

    /** Total additional count of {@code output} that currently fits in the player's inventory. */
    int capacity(ItemStack output);

    /** Whether at least one {@code output} stack fits in the player's inventory. */
    boolean fits(ItemStack output);

    /** Total count of items matching {@code wanted} (item + NBT) currently available. */
    long count(ItemStack wanted);

    /** Removes up to {@code count} items matching {@code wanted} (item + NBT) and returns how many were removed. */
    long remove(ItemStack wanted, long count);

    /**
     * Computes a safe batch count (at least {@code 1}) for the current operation, respecting
     * {@code slotLimit}, available player inventory capacity, and adjacent queued operations.
     */
    int batchSize(int slotLimit);
}
