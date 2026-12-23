package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.feature.recipetree.core.util.ToolWear;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

// A menu may hide, lock or repeat player slots. Use the same rules for planning and withdrawal.
final class ServerInventory {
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
        if (remaining != 0) {
            if (!gathered.isEmpty()) player.getInventory().placeItemBackInInventory(gathered);
            return false;
        }
        if (!gathered.isEmpty()) {
            ItemStack rest = target.safeInsert(gathered);
            if (!rest.isEmpty()) {
                player.getInventory().placeItemBackInInventory(rest);
                return false;
            }
        }
        return target.getItem().getCount() == count && ItemStack.isSameItemSameTags(target.getItem(), wanted);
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
