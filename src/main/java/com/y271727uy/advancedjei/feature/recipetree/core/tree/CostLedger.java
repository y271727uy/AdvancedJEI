package com.y271727uy.advancedjei.feature.recipetree.core.tree;

import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeMath;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import net.minecraft.world.item.ItemStack;
import java.util.List;
import java.util.Map;

public final class CostLedger {
    private CostLedger() {
    }

    static void add(Map<String, MutableCost> map, ItemStack stack, long amount) {
        if (stack == null || stack.isEmpty() || amount <= 0) {
            return;
        }
        String key = IngredientKeys.ingredientKey(stack);
        MutableCost cost = map.get(key);
        if (cost == null) {
            map.put(key, new MutableCost(stack, amount));
        } else {
            cost.amount = TreeMath.safeAdd(cost.amount, amount);
        }
    }

    /** Adds inventory/planner supply using mB for fluids and units for items. */
    public static void addSupply(Map<String, MutableCost> map, ItemStack stack, long units) {
        add(map, stack, TreeStacks.mapAmount(stack, units));
        // A filled container can satisfy a fluid ingredient as well as an
        // explicit bucket ingredient. Keep both keys in the planning map so
        // fluid candidates recurse through inventory/network containers.
        if (FluidRecipeIntegration.fluidKey(stack).isEmpty()) {
            FluidRecipeIntegration.fluidRepresentation(stack).ifPresent(fluid ->
                add(map, fluid, TreeStacks.mapAmount(fluid, units))
            );
        }
    }

    static void addCost(Map<String, MutableCost> map, RecipeTreeNode node, long amount) {
        if (node == null || amount <= 0) {
            return;
        }
        List<ItemStack> alternatives = node.explicitChoice
            ? List.of(node.stack)
            : node.alternatives;
        String key = node.costGroupKey();
        MutableCost cost = map.get(key);
        if (cost == null) {
            map.put(key, new MutableCost(node.stack, alternatives, amount));
        } else {
            cost.amount = TreeMath.safeAdd(cost.amount, amount);
        }
    }

    static long consumeForNode(Map<String, MutableCost> map, RecipeTreeNode node, long desired) {
        if (node == null || desired <= 0) {
            return desired;
        }
        if (FluidRecipeIntegration.fluidKey(node.stack).isPresent()) {
            long perUnit = Math.max(1L, FluidRecipeIntegration.amountForUnits(node.stack, 1));
            long desiredAmount = TreeStacks.mapAmount(node.stack, desired);
            long remainingAmount = consume(map, node.ingredientKey, desiredAmount);
            return remainingAmount <= 0 ? 0 : TreeMath.ceilDiv(remainingAmount, perUnit);
        }
        long remaining = consume(map, node.ingredientKey, desired);
        if (!node.explicitChoice && remaining > 0) {
            for (String key : node.alternativeKeys()) {
                if (!key.equals(node.ingredientKey)) {
                    remaining = consume(map, key, remaining);
                    if (remaining <= 0) {
                        break;
                    }
                }
            }
        }
        return remaining;
    }

    static long consume(Map<String, MutableCost> map, String key, long desired) {
        MutableCost cost = map.get(key);
        if (cost == null || desired <= 0) {
            return desired;
        }
        long used = Math.min(desired, cost.amount);
        cost.amount -= used;
        if (cost.amount <= 0) {
            map.remove(key);
        }
        return desired - used;
    }
}
