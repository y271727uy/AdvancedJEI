package com.y271727uy.advancedjei.api.autocraft;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import java.util.function.Consumer;

/**
 * Optional client-side companion to {@link AutoCraftStorageProvider} for storage sources
 * whose contents are not exposed directly as {@code Slot}s in {@code player.containerMenu}
 * (for example, a synced ME/RS terminal client cache).
 */
@FunctionalInterface
public interface AutoCraftClientStorageProvider {
    /**
     * Emits stacks currently available to {@code player} while {@code menu} is open so the
     * recipe tree UI reflects them in owned/missing counts.
     */
    void collectStock(Player player, AbstractContainerMenu menu, Consumer<ItemStack> consumer);
}
