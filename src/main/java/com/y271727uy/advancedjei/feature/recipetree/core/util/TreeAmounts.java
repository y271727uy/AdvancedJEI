package com.y271727uy.advancedjei.feature.recipetree.core.util;

import com.y271727uy.computatio.api.amount.PlannerAmount;

import java.math.BigInteger;

/** Limits and display of amounts which may exceed a long. */
public final class TreeAmounts {
    public static final int MAX_DIGITS = 1024;
    public static final PlannerAmount MAX = PlannerAmount.of(BigInteger.TEN.pow(MAX_DIGITS).subtract(BigInteger.ONE));
    public static final int MAX_BYTES = MAX.toBigInteger().toByteArray().length;
    // Longer numbers do not fit into a tooltip.
    private static final int FULL_DIGITS = 60;
    private static final String UNITS = "EZYRQ";

    private TreeAmounts() {
    }

    /** At least one and at most {@link #MAX}. */
    public static PlannerAmount order(PlannerAmount amount) {
        return amount.max(PlannerAmount.ONE).min(MAX);
    }

    public static boolean validOrder(PlannerAmount amount) {
        return amount.signum() > 0 && amount.compareTo(MAX) <= 0;
    }

    /** For amounts beyond a long: two or more digits and a unit, or an exponent above those. Rounds down. */
    public static String compact(PlannerAmount amount) {
        String digits = amount.toString();
        int exponent = digits.length() - 1;
        int unit = exponent / 3 - 6;
        if (exponent < 18) return digits;
        int whole = unit < UNITS.length() ? exponent % 3 + 1 : 1;
        String tail = unit < UNITS.length() ? UNITS.substring(unit, unit + 1) : "e" + exponent;
        char tenth = digits.charAt(whole);
        return digits.substring(0, whole) + (whole == 3 || tenth == '0' ? "" : "." + tenth) + tail;
    }

    /** All digits, as long as that is readable. */
    public static String full(PlannerAmount amount) {
        String digits = amount.toString();
        return digits.length() <= FULL_DIGITS ? digits : compact(amount);
    }

    /** All digits of a long, and the short form of anything larger. */
    public static String label(PlannerAmount amount) {
        return amount.fitsLong() ? amount.toString() : compact(amount);
    }
}
