package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import java.util.Locale;

public final class RecipeQuantitiesCheck {
    public static void main(String[] args) {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            check(9_999, "9999");
            check(10_000, "10K");
            check(10_550, "10.6K");
            check(100_500, "101K");
            check(999_999, "1000K");
            check(1_000_000, "1M");
            check(1_500_000_000, "1.5B");
            check(1_000_000_000_000L, "1T");
            check(1_000_000_000_000_000L, "1P");
            check(Long.MAX_VALUE, "9.2E");
            if (!"999mB".equals(FluidRecipeIntegration.formatAmount(999))
                || !"1.5B".equals(FluidRecipeIntegration.formatAmount(1500))) {
                throw new AssertionError("Unexpected fluid label");
            }
            for (long amount : new long[]{0, 1, 999, 1000, 1001, 1500, 2000, Long.MAX_VALUE}) {
                long expected = Math.max(1, amount / 1000 + (amount % 1000 == 0 ? 0 : 1));
                if (FluidRecipeIntegration.containerCount(amount) != expected) throw new AssertionError(amount);
            }
        } finally {
            Locale.setDefault(previous);
        }
    }

    private static void check(long amount, String expected) {
        String actual = RecipeTreeFormat.formatNumber(amount);
        if (!expected.equals(actual)) throw new AssertionError(amount + " -> " + actual);
    }
}
