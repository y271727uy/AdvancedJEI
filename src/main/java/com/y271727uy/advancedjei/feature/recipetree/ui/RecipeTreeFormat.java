package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Progress;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import net.minecraft.world.item.ItemStack;

import java.util.Locale;

final class RecipeTreeFormat {
    private static final String SUFFIXES = " KMBTPE";

    private RecipeTreeFormat() {}

    private static int color(Progress stage, int complete, int partial) {
        var active = RecipeTreeSession.tree();
        if (active == null || !active.craftingMode()) return -1;
        return switch (stage) {
            case COMPLETED -> complete;
            case PARTIAL -> partial;
            default -> -1;
        };
    }

    static int lineColor(Progress stage, boolean hovered) {
        return hovered ? 0xFF8099FF : color(stage, 0xFF30CC88, 0xFFCC44DD);
    }

    static int amountColor(Progress stage) {
        return color(stage, 0xFF55FFAA, 0xFFFF66FF);
    }

    static String formatNodeAmount(ItemStack item, PlannerAmount units) {
        if (FluidRecipeIntegration.fluidKey(item).isPresent()) {
            var volume = FluidRecipeIntegration.amountForUnits(item, units);
            return FluidRecipeIntegration.formatAmount(volume);
        }
        if (PlannerAmount.ONE.equals(units)) return "";
        return units.fitsLong() ? formatNumber(units.longValue()) : TreeAmounts.compact(units);
    }

    static String formatNumber(long value) {
        if (value < 10_000) return Long.toString(value);
        int group = 1;
        long scale = 1000;
        while (value / scale >= 1000) {
            scale *= 1000;
            group++;
        }
        double scaled = (double) value / scale;
        String digits = String.format(Locale.ROOT, scaled >= 100 ? "%.0f" : "%.1f", scaled);
        if (digits.endsWith(".0")) digits = digits.substring(0, digits.length() - 2);
        return digits + SUFFIXES.charAt(group);
    }
}
