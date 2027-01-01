package com.y271727uy.advancedjei.feature.recipetree.core.tree;

/** Standalone boundary checks for tree expansion. */
public final class ExpansionBudgetCheck {
    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    public static void main(String[] args) {
        var exact = new ExpansionBudget(32, 4096);
        for (int depth = 0; depth < 32; depth++) {
            check(exact.allows(depth, 1));
            check(exact.reserve(1));
        }
        check(exact.allows(32, 0) && !exact.depthLimited());
        check(!exact.allows(32, 1) && exact.depthLimited() && !exact.nodeLimited());
        check(exact.used() == 33);

        var full = new ExpansionBudget(32, 4096);
        check(full.allows(0, 4095) && full.reserve(4095));
        check(full.used() == 4096 && full.allows(1, 0) && !full.nodeLimited());
        check(!full.allows(1, 1) && full.nodeLimited() && !full.depthLimited());

        var small = new ExpansionBudget(2, 6);
        check(small.reserve(3)); // root plus three direct input slots
        check(!small.reserve(4) && !small.nodeLimited() && small.used() == 4);
        check(!small.allows(1, 3) && small.nodeLimited());
        check(small.allows(1, 2) && small.reserve(2));
        check(small.used() == 6 && !small.allows(2, 1) && small.depthLimited());
        System.out.println("Depth, node capacity, sibling reservations and prototype fallback passed");
    }
}
