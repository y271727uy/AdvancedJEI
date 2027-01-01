package com.y271727uy.advancedjei.api.autocraft;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import java.util.function.Consumer;

/**
 * Optional server-side extra material source (for example, an adjacent chest, backpack,
 * or storage network exposed by an open crafting terminal).
 * <p>
 * Register via {@link RegisterAutoCraftEvent#registerStorage(AutoCraftStorageProvider)}.
 * If the storage contents are not already present in {@code menu.slots}, consider also
 * registering a matching {@link AutoCraftClientStorageProvider} so the client recipe tree
 * displays accurate owned counts.
 */
public interface AutoCraftStorageProvider {
    /**
     * Returns whether this storage provider supplies additional materials for {@code player}
     * while {@code menu} is open.
     */
    boolean supports(ServerPlayer player, AbstractContainerMenu menu);

    /**
     * Emits all available stacks from this storage source. Implementations should pass
     * non-empty stacks (copies are taken by the caller).
     */
    void collectStock(ServerPlayer player, AbstractContainerMenu menu, Consumer<ItemStack> consumer);

    /**
     * Extracts up to {@code maxCount} items matching {@code wanted} (exact item + NBT) from
     * this storage source.
     *
     * @return the actual number of items extracted (in {@code [0, maxCount]}).
     */
    long extract(ServerPlayer player, AbstractContainerMenu menu, ItemStack wanted, long maxCount);

    /**
     * Optionally accepts leftover or rolled-back items back into this storage source.
     * Any returned remainder is placed back into the player's inventory.
     */
    default ItemStack insertBack(ServerPlayer player, AbstractContainerMenu menu, ItemStack stack) {
        return stack;
    }
}
