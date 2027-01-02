package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Input;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Recipe;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Status;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** A part that has to be reset after every use should not be used more often than necessary, nor be missing. */
public final class FreeLoopsCheck {
    private static final int SMALL = 2, LARGE = 7;

    /** A part with that many states. Using it takes it from the first to the second one, the rest is for resetting it. */
    private static List<Recipe<String>> book(int states, int rings) {
        var result = new ArrayList<Recipe<String>>();
        var parts = new ArrayList<Input<String>>();
        for (int ring = 0; ring < rings; ring++) parts.add(new Input<>(List.of("product" + ring), 1, null));
        result.add(new Recipe<>("goal", "goal", 1, parts));
        for (int ring = 0; ring < rings; ring++) {
            String state = "state" + ring + "/";
            for (int batch : new int[]{1, LARGE}) {
                result.add(new Recipe<>("use" + batch + "/" + ring, "product" + ring, batch,
                    List.of(new Input<>(List.of(state + 0), 1, null), new Input<>(List.of("raw"), batch, null)), Map.of(state + 1, 1L)));
            }
            for (int from = 1; from < states; from++) {
                String next = state + (from + 1) % states;
                result.add(new Recipe<>("turn" + from + "/" + ring, next, 1, List.of(new Input<>(List.of(state + from), 1, null))));
                result.add(new Recipe<>("back" + from + "/" + ring, state + from, 1, List.of(new Input<>(List.of(next), 1, null))));
            }
        }
        return result;
    }

    private static long weight(Recipe<String> recipe) {
        String id = (String) recipe.id();
        return id.equals("goal") ? 0 : id.startsWith("use1") ? SMALL : id.startsWith("use") ? LARGE + 1 : id.startsWith("turn") ? 1 : 3;
    }

    /** What the plan costs, after going through all of it step by step. -1 if materials are missing. */
    private static long cost(List<Recipe<String>> recipes, long times, Map<String, Long> stock) {
        var planner = new BulkPlanner<String>(new BulkPlanner.Book<>() {
            @Override
            public List<Recipe<String>> producing(Input<String> input) {
                return recipes.stream().filter(recipe -> input.options().contains(recipe.output())
                    || recipe.sides().keySet().stream().anyMatch(input.options()::contains)).toList();
            }

            @Override
            public long weight(Recipe<String> recipe) { return FreeLoopsCheck.weight(recipe); }
        }, stock, recipes.get(0), times);
        var status = planner.advance(System.nanoTime() + 60_000_000_000L);
        if (status == Status.MISSING) return -1;
        if (status != Status.SUCCESS) throw new AssertionError(status + " with " + stock);
        var held = new HashMap<>(stock);
        long cost = 0, made = 0;
        for (var round : planner.rounds()) for (long lap = round.times().longValue(); lap > 0; lap--) for (var step : round.steps()) {
            long runs = step.times().longValue();
            for (int i = 0; i < step.supplies().size(); i++) {
                long need = runs * step.recipe().inputs().get(i).amount();
                for (var supply : step.supplies().get(i).entrySet()) {
                    need -= supply.getValue().longValue();
                    if (held.merge(supply.getKey(), -supply.getValue().longValue(), Long::sum) < 0) throw new AssertionError("lacks " + supply);
                }
                if (need != 0) throw new AssertionError("wrong amount");
            }
            cost += runs * weight(step.recipe());
            if (step.recipe() == recipes.get(0)) made += runs;
            else held.merge(step.recipe().output(), runs * step.recipe().yield(), Long::sum);
            step.recipe().sides().forEach((side, amount) -> held.merge(side, runs * amount, Long::sum));
        }
        if (made != times) throw new AssertionError("made " + made);
        return cost;
    }

    /** The least that a single ring can cost with parts in these states. */
    private static long least(int states, long times, long raw, int[] parts) {
        long best = Long.MAX_VALUE;
        for (long large = 0; large <= times / LARGE + 1; large++) {
            long small = Math.max(0, times - large * LARGE), uses = small + large;
            if (small + large * LARGE > raw) continue;
            for (int chosen = 1; chosen < 1 << parts.length; chosen++) {
                int count = Integer.bitCount(chosen);
                if (count > uses) continue;
                long cost = small * SMALL + large * (LARGE + 1) + (uses - count) * (states - 1);
                for (int i = 0; i < parts.length; i++) if ((chosen >> i & 1) != 0) cost += (states - parts[i]) % states;
                best = Math.min(best, cost);
            }
        }
        return best == Long.MAX_VALUE ? -1 : best;
    }

    private static void expect(long expected, long actual, String what) {
        if (expected != actual) throw new AssertionError(what + ": " + actual + " instead of " + expected);
    }

    public static void main(String[] args) {
        // Seven large batches and four small ones, not six and eleven. Every use less saves a whole turn.
        expect(7 * 8 + 4 * 2 + 10 * 15, cost(book(16, 1), 53, Map.of("raw", 53L, "state0/0", 1L)), "exact");
        // Nothing is missing if the part is just in another state, but it is if there is none.
        expect(7 * 8 + 4 * 2 + 10 * 15 + 11, cost(book(16, 1), 53, Map.of("raw", 53L, "state0/5", 1L)), "other state");
        expect(-1, cost(book(16, 1), 53, Map.of("raw", 53L)), "no part");
        expect(-1, cost(book(16, 1), 53, Map.of("raw", 52L, "state0/0", 1L)), "no material");
        var random = new Random(7);
        int plans = 0;
        for (int i = 0; i < 300; i++) {
            int states = 2 + random.nextInt(9);
            long times = 3 + random.nextInt(60), raw = times - 1 + random.nextInt(3);
            var stock = new HashMap<>(Map.of("raw", raw));
            int[] parts = new int[1 + random.nextInt(2)];
            for (int k = 0; k < parts.length; k++) stock.merge("state0/" + (parts[k] = random.nextInt(states)), 1L, Long::sum);
            long cost = cost(book(states, 1), times, stock);
            if (raw == times || raw < times) expect(least(states, times, raw, parts), cost, "book " + i);
            else if (cost < least(states, times, raw, parts)) throw new AssertionError("book " + i + " is too good");
            if (cost >= 0) plans++;
        }
        // Several parts that compete for the same material.
        for (int rings = 2; rings <= 6; rings++) {
            var stock = new HashMap<>(Map.of("raw", 53L * rings));
            for (int ring = 0; ring < rings; ring++) stock.put("state" + ring + "/0", 1L);
            expect((7 * 8 + 4 * 2 + 10 * 15L) * rings, cost(book(16, rings), 53, stock), rings + " rings");
            stock.merge("raw", -1L, Long::sum);
            expect(-1, cost(book(16, rings), 53, stock), rings + " rings with too little");
        }
        System.out.println("free loops OK, " + plans + " plans");
    }
}
