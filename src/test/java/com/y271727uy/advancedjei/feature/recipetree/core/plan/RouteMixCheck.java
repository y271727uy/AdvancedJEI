package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import java.util.Arrays;
import java.util.List;

/** Run directly with Java 17 and Computatio. No game classes needed. */
public final class RouteMixCheck {
    // An order takes 2 parts. A part is made from 1 iron or 1 tin. Rows are parts, iron and tin.
    private static RouteMix mix(double iron, double tin) {
        return new RouteMix(3, List.of(new RouteMix.Column(new int[]{0}, new double[]{2}),
            new RouteMix.Column(new int[]{1, 0}, new double[]{1, -1}),
            new RouteMix.Column(new int[]{2, 0}, new double[]{1, -1})), new double[]{0, iron, tin}, new double[]{0.1, 0.1, 0.1});
    }

    private static double[] solve(RouteMix mix) {
        while (mix.step()) { }
        return mix.answer();
    }

    private static void expect(double[] share, double iron, double tin) {
        if (share == null || share.length != 3 || Math.abs(share[0] - 1) > 1e-6 || share[1] + share[2] < 2 - 1e-6
            || share[1] > iron + 1e-6 || share[2] > tin + 1e-6) throw new AssertionError(Arrays.toString(share));
    }

    private static void expectNone(double[] share) {
        if (share != null) throw new AssertionError(Arrays.toString(share));
    }

    public static void main(String[] args) {
        expect(solve(mix(1.5, 1)), 1.5, 1);
        expect(solve(mix(1, 1)), 1, 1);
        expectNone(solve(mix(1, 0.9)));

        // Changes continue from the last answer, also after there was none.
        var changed = mix(5, 5);
        solve(changed);
        changed.tighten(1, 4);
        expect(solve(changed), 1, 5);
        changed.ban(1);
        expect(solve(changed), 0, 5);
        changed.tighten(2, 4);
        expectNone(solve(changed));

        // Stock beyond the range of a double is simply plenty.
        double endless = Double.POSITIVE_INFINITY;
        expect(solve(mix(endless, 0)), endless, 0);
        var drained = mix(endless, 5);
        solve(drained);
        drained.tighten(1, endless);
        expect(solve(drained), endless, 5);
        drained.tighten(2, endless);
        expectNone(solve(drained));
        System.out.println("route mix OK");
    }
}
