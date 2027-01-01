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

    static void addPlanRemainder(Map<String, MutableCost> map, ItemStack stack, PlannerAmount units) {
        if (stack == null || stack.isEmpty() || units.signum() <= 0) {
            return;
        }
        if (FluidRecipeIntegration.fluidKey(stack).isPresent()) {
            add(map, unitFluidStack(stack), TreeStacks.mapAmount(stack, units));
        } else {
            add(map, stack, units);
        }
    }

    /** Adds inventory/planner supply using mB for fluids and units for items. */
    public static void addSupply(Map<String, MutableCost> map, ItemStack stack, PlannerAmount units) {
        if (stack == null || stack.isEmpty() || units.signum() <= 0) {
            return;
        }
        if (FluidRecipeIntegration.fluidKey(stack).isPresent()) {
            add(map, unitFluidStack(stack), TreeStacks.mapAmount(stack, units));
            return;
        }
        add(map, stack, units);
        // A filled container can satisfy a fluid ingredient as well as an
        // explicit bucket ingredient. Keep both keys in the planning map so
        // fluid candidates recurse through inventory/network containers.
        FluidRecipeIntegration.fluidRepresentation(stack).ifPresent(fluid ->
            add(map, unitFluidStack(fluid), TreeStacks.mapAmount(fluid, units))
        );
    }

    static String costKey(RecipeTreeNode node) {
        return FluidRecipeIntegration.fluidKey(node.stack).isPresent()
            ? node.ingredientKey
            : node.costGroupKey();
    }

    static void addCost(Map<String, MutableCost> map, RecipeTreeNode node, PlannerAmount amount) {
        if (node == null || amount.signum() <= 0) {
            return;
        }
        List<ItemStack> alternatives = node.explicitChoice
            ? List.of(node.stack)
            : node.alternatives;
        String key = costKey(node);
        boolean fluid = FluidRecipeIntegration.fluidKey(node.stack).isPresent();
        PlannerAmount normalizedAmount = fluid ? TreeStacks.mapAmount(node.stack, amount) : amount;
        if (normalizedAmount.signum() <= 0) {
            return;
        }
        MutableCost cost = map.get(key);
        if (cost == null) {
            ItemStack representative = fluid ? unitFluidStack(node.stack) : node.stack;
            map.put(key, new MutableCost(representative, alternatives, normalizedAmount));
        } else {
            cost.amount = cost.amount.add(normalizedAmount);
        }
    }

    static PlannerAmount consumeForNode(Map<String, MutableCost> map, RecipeTreeNode node, PlannerAmount desired) {
        if (node == null || desired.signum() <= 0) {
            return desired;
        }
        if (FluidRecipeIntegration.fluidKey(node.stack).isPresent()) {
            long perUnit = Math.max(1L, FluidRecipeIntegration.amountForUnits(node.stack, 1));
            PlannerAmount desiredAmount = TreeStacks.mapAmount(node.stack, desired);
            PlannerAmount remainingAmount = consumeFluid(map, node.ingredientKey, desiredAmount);
            return remainingAmount.signum() <= 0 ? PlannerAmount.ZERO : remainingAmount.ceilDiv(PlannerAmount.of(perUnit));
        }
        PlannerAmount remaining = consumeItem(map, node.ingredientKey, desired);
        if (!node.explicitChoice && remaining.signum() > 0) {
            for (String key : node.alternativeKeys()) {
                if (!key.equals(node.ingredientKey)) {
                    remaining = consumeItem(map, key, remaining);
                    if (remaining.signum() <= 0) {
                        break;
                    }
                }
            }
        }
        return remaining;
    }

    static PlannerAmount consumeFluid(Map<String, MutableCost> map, String fluidKey, PlannerAmount desiredMb) {
        PlannerAmount remaining = consume(map, fluidKey, desiredMb);
        PlannerAmount used = desiredMb.subtract(remaining);
        if (used.signum() <= 0) {
            return remaining;
        }
        // Cap container aliases whose carried fluid exceeds the remaining fluid pool so
        // the same filled container cannot be spent once as fluid and again as an item.
        MutableCost fluidPool = map.get(fluidKey);
        PlannerAmount fluidLeft = fluidPool == null ? PlannerAmount.ZERO : fluidPool.amount;
        var iterator = map.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (entry.getKey().equals(fluidKey)) continue;
            MutableCost candidate = entry.getValue();
            if (FluidRecipeIntegration.fluidKey(candidate.stack).isPresent()) continue;
            var carried = FluidRecipeIntegration.displayFluid(candidate.stack);
            if (carried.isEmpty() || !fluidKey.equals(FluidRecipeIntegration.fluidKey(carried.get()))) continue;
            long perContainer = carried.get().getAmount();
            if (perContainer <= 0) continue;
            PlannerAmount maxContainers = fluidLeft.divide(PlannerAmount.of(perContainer));
            if (maxContainers.signum() <= 0) {
                iterator.remove();
            } else if (candidate.amount.compareTo(maxContainers) > 0) {
                candidate.amount = maxContainers;
            }
        }
        return remaining;
    }

    static PlannerAmount consumeItem(Map<String, MutableCost> map, String key, PlannerAmount desired) {
        MutableCost existing = map.get(key);
        if (existing == null || desired.signum() <= 0) {
            return desired;
        }
        ItemStack stack = existing.stack;
        PlannerAmount remaining = consume(map, key, desired);
        PlannerAmount used = desired.subtract(remaining);
        if (used.signum() > 0 && FluidRecipeIntegration.fluidKey(stack).isEmpty()) {
            FluidRecipeIntegration.fluidRepresentation(stack).ifPresent(fluid ->
                consume(map, IngredientKeys.ingredientKey(fluid), TreeStacks.mapAmount(fluid, used))
            );
        }
        return remaining;
    }

    private static ItemStack unitFluidStack(ItemStack stack) {
        String key = FluidRecipeIntegration.fluidKey(stack).orElse("");
        if (key.isEmpty()) {
            return stack;
        }
        return FluidRecipeIntegration.representativeForKey(key, 1L).orElse(stack);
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
