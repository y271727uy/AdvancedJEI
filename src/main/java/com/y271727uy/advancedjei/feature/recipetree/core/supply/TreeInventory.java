package com.y271727uy.advancedjei.feature.recipetree.core.supply;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.CostLedger;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.MutableCost;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeMath;
import net.minecraft.world.item.ItemStack;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class TreeInventory {
    private TreeInventory() {
    }

    private static Map<String, MutableCost> cachedInventory = Map.of();
    private static Map<String, Long> cachedInventoryAmounts = Map.of();
    private static Object cachedInventoryMenu;
    private static long cachedInventoryGameTime = Long.MIN_VALUE;

    private static Map<String, MutableCost> playerInventory() {
        Map<String, MutableCost> result = new LinkedHashMap<>();
        forEachStack(stack -> CostLedger.addSupply(result, stack, PlannerAmount.of(stack.getCount())));
        return result;
    }

    public static void forEachStack(java.util.function.Consumer<ItemStack> action) {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) {
            return;
        }
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty()) {
                action.accept(stack);
            }
        }
        // Items in the currently open container are also available to the
        // recipe tree. Exclude the player's own inventory slots because they
        // are already included above (and appear in most container menus).
        var menu = player.containerMenu;
        if (menu != null && menu != player.inventoryMenu) {
            for (var slot : menu.slots) {
                if (slot.container == inventory
                    || slot.container instanceof net.minecraft.world.inventory.ResultContainer
                    || slot instanceof net.minecraft.world.inventory.FurnaceResultSlot) {
                    continue;
                }
                ItemStack stack = slot.getItem();
                if (!stack.isEmpty()) {
                    action.accept(stack);
                }
            }
        }
    }

    public static net.minecraft.world.inventory.AbstractContainerMenu activeMenu() {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        return player == null ? null : player.containerMenu;
    }

    public static void refreshInventory() {
        cachedInventoryGameTime = Long.MIN_VALUE;
        CandidateSupply.invalidateContext();
    }

    public static void clear() {
        cachedInventory = Map.of();
        cachedInventoryAmounts = Map.of();
        cachedInventoryMenu = null;
        cachedInventoryGameTime = Long.MIN_VALUE;
    }

    private static void ensureInventoryFresh() {
        var menu = activeMenu();
        long gameTime = RecipeTree.analysisGameTime();
        if (menu == cachedInventoryMenu
            && gameTime == cachedInventoryGameTime) {
            return;
        }
        Map<String, MutableCost> fresh = playerInventory();
        cachedInventoryMenu = menu;
        cachedInventoryGameTime = gameTime;
        if (fresh.isEmpty()) {
            cachedInventory = Map.of();
            cachedInventoryAmounts = Map.of();
            return;
        }
        cachedInventory = fresh;
        Map<String, Long> amounts = new LinkedHashMap<>(fresh.size() * 2);
        for (Map.Entry<String, MutableCost> entry : fresh.entrySet()) {
            amounts.put(entry.getKey(), entry.getValue().amount.longValueSaturated());
        }
        cachedInventoryAmounts = Map.copyOf(amounts);
    }

    /** Reuses one inventory scan for all consumers in a tick. */
    public static Map<String, MutableCost> inventorySnapshot() {
        ensureInventoryFresh();
        return copyInventory(cachedInventory);
    }

    public static Map<String, MutableCost> copyInventory(Map<String, MutableCost> source) {
        if (source.isEmpty()) {
            return new LinkedHashMap<>();
        }
        Map<String, MutableCost> copy = new LinkedHashMap<>(source.size() * 2);
        for (Map.Entry<String, MutableCost> entry : source.entrySet()) {
            MutableCost value = entry.getValue();
            copy.put(entry.getKey(), new MutableCost(value.stack, value.alternatives, value.amount));
        }
        return copy;
    }

    /** Immutable amount view used by bookmark refreshes without rescanning storage. */
    public static Map<String, Long> inventoryAmounts() {
        ensureInventoryFresh();
        return cachedInventoryAmounts;
    }

    public static long inventoryAmount(Collection<ItemStack> alternatives, Map<String, Long> amounts) {
        if (alternatives == null || alternatives.isEmpty() || amounts == null || amounts.isEmpty()) {
            return 0L;
        }
        long total = 0L;
        Set<String> keys = new HashSet<>();
        for (ItemStack alternative : alternatives) {
            if (alternative != null && !alternative.isEmpty()) {
                keys.add(IngredientKeys.ingredientKey(alternative));
            }
        }
        for (String key : keys) {
            total = TreeMath.safeAdd(total, amounts.getOrDefault(key, 0L));
        }
        return total;
    }

    public static long inventoryAmountFromCosts(Collection<ItemStack> alternatives, Map<String, MutableCost> inventory) {
        if (alternatives == null || alternatives.isEmpty() || inventory == null || inventory.isEmpty()) {
            return 0L;
        }
        long total = 0L;
        Set<String> keys = new HashSet<>();
        for (ItemStack alternative : alternatives) {
            if (alternative != null && !alternative.isEmpty()) {
                keys.add(IngredientKeys.ingredientKey(alternative));
            }
        }
        for (String key : keys) {
            MutableCost value = inventory.get(key);
            if (value != null) {
                total = TreeMath.safeAdd(total, value.amount.longValueSaturated());
            }
        }
        return total;
    }

    public static Map<String, Long> playerInventoryAmounts() {
        return inventoryAmounts();
    }

    public static long inventoryAmount(ItemStack wanted) {
        if (wanted == null || wanted.isEmpty()) {
            return 0L;
        }
        return inventoryAmounts().getOrDefault(IngredientKeys.ingredientKey(wanted), 0L);
    }

    public static long inventoryAmount(Collection<ItemStack> alternatives) {
        return inventoryAmount(alternatives, inventoryAmounts());
    }
}
