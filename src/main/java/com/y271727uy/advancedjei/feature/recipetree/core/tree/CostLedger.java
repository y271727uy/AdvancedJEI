package com.y271727uy.advancedjei.feature.recipetree.core.tree;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import net.minecraft.world.item.ItemStack;
import java.util.List;
import java.util.Map;

public final class CostLedger {
    private CostLedger() {
    }

    static void add(Map<String, MutableCost> map, ItemStack stack, PlannerAmount amount) {
        if (stack == null || stack.isEmpty() || amount.signum() <= 0) {
            return;
        }
        String key = IngredientKeys.ingredientKey(stack);
        MutableCost cost = map.get(key);
        if (cost == null) {
            map.put(key, new MutableCost(stack, amount));
        } else {
            cost.amount = cost.amount.add(amount);
        }
    }

    /** Adds inventory/planner supply using mB for fluids and units for items. */
    public static void addSupply(Map<String, MutableCost> map, ItemStack stack, PlannerAmount units) {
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

    static void addCost(Map<String, MutableCost> map, RecipeTreeNode node, PlannerAmount amount) {
        if (node == null || amount.signum() <= 0) {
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
            cost.amount = cost.amount.add(amount);
        }
    }

    static PlannerAmount consumeForNode(Map<String, MutableCost> map, RecipeTreeNode node, PlannerAmount desired) {
        if (node == null || desired.signum() <= 0) {
            return desired;
        }
        if (FluidRecipeIntegration.fluidKey(node.stack).isPresent()) {
            long perUnit = Math.max(1L, FluidRecipeIntegration.amountForUnits(node.stack, 1));
            PlannerAmount desiredAmount = TreeStacks.mapAmount(node.stack, desired);
            PlannerAmount remainingAmount = consume(map, node.ingredientKey, desiredAmount);
            return remainingAmount.signum() <= 0 ? PlannerAmount.ZERO : remainingAmount.ceilDiv(PlannerAmount.of(perUnit));
        }
        PlannerAmount remaining = consume(map, node.ingredientKey, desired);
        if (!node.explicitChoice && remaining.signum() > 0) {
            for (String key : node.alternativeKeys()) {
                if (!key.equals(node.ingredientKey)) {
                    remaining = consume(map, key, remaining);
                    if (remaining.signum() <= 0) {
                        break;
                    }
                }
            }
        }
        return remaining;
    }

    static PlannerAmount consume(Map<String, MutableCost> map, String key, PlannerAmount desired) {
        MutableCost cost = map.get(key);
        if (cost == null || desired.signum() <= 0) {
            return desired;
        }
        PlannerAmount used = desired.min(cost.amount);
        cost.amount = cost.amount.subtract(used);
        if (cost.amount.signum() <= 0) {
            map.remove(key);
        }
        return desired.subtract(used);
    }
}
