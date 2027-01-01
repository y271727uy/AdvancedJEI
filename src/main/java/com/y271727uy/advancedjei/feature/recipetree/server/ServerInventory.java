package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.api.autocraft.AutoCraftStorageProvider;
import com.y271727uy.advancedjei.feature.recipetree.core.util.ToolWear;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

// A menu may hide, lock or repeat player slots. Use the same rules for planning and withdrawal.
final class ServerInventory {
    private record StorageTake(AutoCraftStorageProvider provider, int amount) {}

    private static boolean usable(ServerPlayer player, Slot source) {
        return source.container == player.getInventory() && source.getContainerSlot() >= 0
            && source.getContainerSlot() < player.getInventory().items.size()
            && source.isActive() && source.mayPickup(player) && source.hasItem()
            && (source.getItem().getCount() == 1 || source.allowModification(player));
    }

    static List<ItemStack> snapshot(ServerPlayer player) {
        var seen = new BitSet();
        var stock = new ArrayList<ItemStack>();
        for (Slot slot : player.containerMenu.slots) {
            if (!usable(player, slot) || seen.get(slot.getContainerSlot())) continue;
            seen.set(slot.getContainerSlot());
            stock.add(slot.getItem().copy());
        }
        var storages = AutoCraftRegistry.storages();
        if (!storages.isEmpty()) {
            var menu = player.containerMenu;
            for (var provider : storages) {
                if (!provider.supports(player, menu)) continue;
                provider.collectStock(player, menu, stack -> {
                    if (stack != null && !stack.isEmpty()) stock.add(stack.copy());
                });
            }
        }
        return stock;
    }

    static boolean insertOne(ServerPlayer player, Slot target, ItemStack wanted) {
        return insert(player, target, wanted, 1);
    }

    static boolean insert(ServerPlayer player, Slot target, ItemStack wanted, int count) {
        if (count < 1 || count > target.getMaxStackSize(wanted)
            || !target.isActive() || target.hasItem() || !target.mayPlace(wanted)) return false;
        int remaining = count;
        ItemStack gathered = ItemStack.EMPTY;
        for (Slot source : player.containerMenu.slots) {
            if (!usable(player, source) || !ItemStack.isSameItemSameTags(source.getItem(), wanted)) continue;
            ItemStack removed = source.safeTake(remaining, remaining, player);
            if (removed.isEmpty()) continue;
            remaining -= removed.getCount();
            if (gathered.isEmpty()) {
                gathered = removed;
            } else if (ItemStack.isSameItemSameTags(gathered, removed)) {
                gathered.grow(removed.getCount());
            } else {
                ItemStack rest = target.safeInsert(gathered);
                if (!rest.isEmpty()) {
                    player.getInventory().placeItemBackInInventory(rest);
                    player.getInventory().placeItemBackInInventory(removed);
                    return false;
                }
                gathered = removed;
            }
            if (remaining == 0) break;
        }
        List<StorageTake> storageTakes = null;
        var storages = AutoCraftRegistry.storages();
        if (remaining > 0 && !storages.isEmpty()) {
            var menu = player.containerMenu;
            ItemStack unit = wanted.copyWithCount(1);
            for (var provider : storages) {
                if (remaining == 0) break;
                if (!provider.supports(player, menu)) continue;
                long taken = Math.min(remaining, Math.max(0L, provider.extract(player, menu, unit, remaining)));
                if (taken <= 0) continue;
                int takenInt = (int) taken;
                remaining -= takenInt;
                if (storageTakes == null) storageTakes = new ArrayList<>(1);
                storageTakes.add(new StorageTake(provider, takenInt));
                if (gathered.isEmpty()) {
                    gathered = wanted.copyWithCount(takenInt);
                } else {
                    gathered.grow(takenInt);
                }
            }
        }
        if (remaining != 0) {
            rollbackGathered(player, gathered, storageTakes);
            return false;
        }
        if (!gathered.isEmpty()) {
            ItemStack rest = target.safeInsert(gathered);
            if (!rest.isEmpty()) {
                rollbackGathered(player, rest, storageTakes);
                return false;
            }
        }
        return target.getItem().getCount() == count && ItemStack.isSameItemSameTags(target.getItem(), wanted);
    }

    private static void rollbackGathered(ServerPlayer player, ItemStack stack, List<StorageTake> storageTakes) {
        if (stack.isEmpty()) return;
        ItemStack remaining = stack.copy();
        if (storageTakes != null) {
            var menu = player.containerMenu;
            for (int i = storageTakes.size() - 1; i >= 0 && !remaining.isEmpty(); i--) {
                var take = storageTakes.get(i);
                int send = Math.min(take.amount(), remaining.getCount());
                ItemStack chunk = remaining.split(send);
                ItemStack rejected = take.provider().insertBack(player, menu, chunk);
                if (rejected != null && !rejected.isEmpty()) {
                    player.getInventory().placeItemBackInInventory(rejected);
                }
            }
        }
        if (!remaining.isEmpty()) {
            player.getInventory().placeItemBackInInventory(remaining);
        }
    }

    static void returnSlot(ServerPlayer player, Slot slot) {
        if (slot.hasItem() && slot.mayPickup(player)) {
            ItemStack stack = slot.safeTake(slot.getItem().getCount(), Integer.MAX_VALUE, player);
            if (!stack.isEmpty()) player.getInventory().placeItemBackInInventory(stack);
        }
        player.getInventory().setChanged();
    }

    /** The most worn item that is the same as {@code wanted} apart from that, or null. */
    static ItemStack tool(ServerPlayer player, ItemStack wanted, boolean sameWear) {
        ItemStack best = null;
        for (ItemStack stack : snapshot(player)) {
            if (!stack.is(wanted.getItem()) || !ToolWear.same(stack, wanted)
                || sameWear && stack.getDamageValue() != wanted.getDamageValue()) continue;
            if (best == null || stack.getDamageValue() > best.getDamageValue()) best = stack;
        }
        return best == null ? null : best.copyWithCount(1);
    }

    static long count(ServerPlayer player, ItemStack wanted) {
        long count = 0;
        for (ItemStack stack : snapshot(player)) if (ItemStack.isSameItemSameTags(stack, wanted)) count += stack.getCount();
        return count;
    }

    static long remove(ServerPlayer player, ItemStack wanted, long count) {
        long left = count;
        for (Slot source : player.containerMenu.slots) {
            if (left == 0) break;
            if (!usable(player, source) || !ItemStack.isSameItemSameTags(source.getItem(), wanted)) continue;
            int most = (int) Math.min(left, Integer.MAX_VALUE);
            left -= source.safeTake(most, most, player).getCount();
        }
        var storages = AutoCraftRegistry.storages();
        if (left > 0 && !storages.isEmpty()) {
            var menu = player.containerMenu;
            ItemStack unit = wanted.copyWithCount(1);
            for (var provider : storages) {
                if (left == 0) break;
                if (!provider.supports(player, menu)) continue;
                long taken = Math.min(left, Math.max(0L, provider.extract(player, menu, unit, left)));
                left -= taken;
            }
        }
        return count - left;
    }

    static boolean fits(ServerPlayer player, ItemStack output) {
        return capacity(player, output) >= output.getCount();
    }

    static int capacity(ServerPlayer player, ItemStack output) {
        // Mods allow stacks of a billion items.
        long space = 0;
        for (var stack : player.getInventory().items) {
            if (stack.isEmpty()) space += output.getMaxStackSize();
            else if (ItemStack.isSameItemSameTags(stack, output)) space += Math.max(0, stack.getMaxStackSize() - stack.getCount());
        }
        return (int) Math.min(Integer.MAX_VALUE, space);
    }
}
