package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Cost;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTreeNode;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import net.minecraft.world.item.ItemStack;

import java.util.Locale;

final class RecipeTreeFormat {
    private RecipeTreeFormat() {
    }

    static int lineColor(RecipeTreeNode node, boolean hovered) {
        if (hovered) {
            return 0xFF8099FF;
        }
        RecipeTree tree = RecipeTreeSession.tree();
        if (tree != null && tree.craftingMode()) {
            return switch (node.progress()) {
                case COMPLETED -> 0xFF30CC88;
                case PARTIAL -> 0xFFCC44DD;
                case UNSTARTED -> 0xFFFFFFFF;
            };
        }
        return 0xFFFFFFFF;
    }

    static int amountColor(RecipeTreeNode node) {
        RecipeTree tree = RecipeTreeSession.tree();
        if (tree != null && tree.craftingMode()) {
            return switch (node.progress()) {
                case COMPLETED -> 0xFF55FFAA;
                case PARTIAL -> 0xFFFF66FF;
                case UNSTARTED -> 0xFFFFFFFF;
            };
        }
        return 0xFFFFFFFF;
    }

    static int costColor(Cost cost) {
        RecipeTree tree = RecipeTreeSession.tree();
        if (tree == null || !tree.craftingMode()) {
            return 0xFFFFFFFF;
        }
        boolean fluid = FluidRecipeIntegration.treeFluid(cost.stack()).isPresent();
        PlannerAmount required = fluid
            ? FluidRecipeIntegration.amountForUnits(cost.stack(), cost.required())
            : cost.required();
        return required.compareTo(PlannerAmount.of(cost.supplied())) <= 0 ? 0xFF55FFAA : 0xFFFF5555;
    }

    static String costText(Cost cost, boolean leftover) {
        RecipeTree tree = RecipeTreeSession.tree();
        boolean fluid = FluidRecipeIntegration.treeFluid(cost.stack()).isPresent();
        if (!leftover && tree != null && tree.craftingMode()) {
            String supplied = fluid
                ? FluidRecipeIntegration.formatAmount(cost.supplied())
                : formatNumber(cost.supplied());
            return supplied
                + "/" + quantityText(cost.stack(), cost.required(), fluid);
        }
        return !fluid && cost.required().equals(PlannerAmount.ONE)
            ? ""
            : quantityText(cost.stack(), cost.required(), fluid);
    }

    static String formatNodeAmount(ItemStack stack, PlannerAmount amount) {
        boolean fluid = FluidRecipeIntegration.treeFluid(stack).isPresent();
        if (!fluid && amount.equals(PlannerAmount.ONE)) {
            return "";
        }
        return quantityText(stack, amount, fluid);
    }

    private static String quantityText(ItemStack stack, PlannerAmount units, boolean fluid) {
        if (fluid) {
            return FluidRecipeIntegration.formatAmount(FluidRecipeIntegration.amountForUnits(stack, units));
        }
        return units.fitsLong() ? formatNumber(units.longValue()) : TreeAmounts.compact(units);
    }

    static String formatNumber(long amount) {
        if (amount >= 1_000_000_000_000_000_000L) {
            return trim(amount / 1e18) + "E";
        }
        if (amount >= 1_000_000_000_000_000L) {
            return trim(amount / 1e15) + "P";
        }
        if (amount >= 1_000_000_000_000L) {
            return trim(amount / 1e12) + "T";
        }
        if (amount >= 1_000_000_000L) {
            return trim(amount / 1_000_000_000.0) + "B";
        }
        if (amount >= 1_000_000L) {
            return trim(amount / 1_000_000.0) + "M";
        }
        if (amount >= 10_000L) {
            return trim(amount / 1_000.0) + "K";
        }
        return Long.toString(amount);
    }

    private static String trim(double value) {
        return value >= 100
            ? String.format(Locale.ROOT, "%.0f", value)
            : String.format(Locale.ROOT, "%.1f", value).replace(".0", "");
    }
}
