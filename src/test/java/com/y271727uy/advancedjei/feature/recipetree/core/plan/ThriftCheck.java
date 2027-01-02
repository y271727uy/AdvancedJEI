package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Input;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Recipe;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Status;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Plans that work should not waste anything either. */
public final class ThriftCheck {
    // Like "9 ingot = 1 block". The first one is the order.
    private static List<Recipe<String>> recipes(String... lines) {
        var result = new ArrayList<Recipe<String>>();
        for (String line : lines) {
            String[] sides = line.split(" = "), made = sides[0].split(" ");
            var inputs = new ArrayList<Input<String>>();
            for (String input : sides[1].split(", ")) {
                String[] parts = input.split(" ");
                inputs.add(new Input<>(List.of(parts[1].split("\\|")), Integer.parseInt(parts[0]), null));
            }
            result.add(new Recipe<>(result.size(), made[1], Long.parseLong(made[0]), inputs));
        }
        return result;
    }

    /** How often each recipe runs, after checking that the plan works. */
    private static Map<Integer, Long> runs(List<Recipe<String>> recipes, long times, Map<String, Long> stock, int picked) {
        var planner = new BulkPlanner<String>(new BulkPlanner.Book<>() {
            @Override
            public List<Recipe<String>> producing(Input<String> input) {
                return recipes.stream().filter(recipe -> input.options().contains(recipe.output())).toList();
            }

            @Override
            public boolean picked(Recipe<String> recipe) { return recipe.id().equals(picked); }
        }, stock, recipes.get(0), times);
        if (planner.advance(Long.MAX_VALUE + System.nanoTime()) != Status.SUCCESS) throw new AssertionError(planner.status() + " for " + recipes);
        var held = new HashMap<String, PlannerAmount>();
        stock.forEach((material, amount) -> held.put(material, PlannerAmount.of(amount)));
        var result = new HashMap<Integer, Long>();
        for (var step : planner.steps()) {
            for (int i = 0; i < step.supplies().size(); i++) {
                var need = step.times().multiply(step.recipe().inputs().get(i).amount());
                for (var supply : step.supplies().get(i).entrySet()) {
                    need = need.subtract(supply.getValue());
                    if (held.merge(supply.getKey(), supply.getValue().negate(), PlannerAmount::add).signum() < 0) throw new AssertionError("lacks " + supply);
                }
                if (need.signum() != 0) throw new AssertionError("wrong amount");
            }
            held.merge(step.recipe().output(), step.times().multiply(step.recipe().yield()), PlannerAmount::add);
            result.merge((Integer) step.recipe().id(), step.times().longValue(), Long::sum);
        }
        if (!result.get(0).equals(times)) throw new AssertionError("runs " + result);
        return result;
    }

    private static void expect(Map<Integer, Long> expected, Map<Integer, Long> runs) {
        if (!expected.equals(runs)) throw new AssertionError(expected + " != " + runs);
    }

    public static void main(String[] args) {
        // One at a time takes as much, but far longer.
        var batches = recipes("1 goal = 1 part", "1 part = 1 ore", "50 part = 50 ore", "7 part = 7 ore");
        expect(Map.of(0, 1_000L, 2, 20L), runs(batches, 1_000, Map.of("ore", 5_000L), -1));
        // Unless the player wants it that way.
        expect(Map.of(0, 1_000L, 1, 1_000L), runs(batches, 1_000, Map.of("ore", 5_000L), 1));
        // Nothing may be wasted for that either.
        var exact = runs(batches, 1_003, Map.of("ore", 1_003L), -1);
        if (exact.get(2) != 20) throw new AssertionError("batches: " + exact);
        // The cheaper of two ways, whichever comes first. A diamond is not as good as a cobblestone.
        var choice = recipes("1 goal = 1 part", "1 part = 1 diamond", "1 part = 3 stone");
        expect(Map.of(0, 100L, 2, 100L), runs(choice, 100, Map.of("diamond", 120L, "stone", 9_000L), -1));
        // Packed and unpacked again for nothing, without any ore to measure it by.
        var metal = recipes("1 goal = 1 ingot", "9 ingot = 1 block", "1 block = 9 ingot", "1 ingot = 9 nugget", "9 nugget = 1 ingot");
        expect(Map.of(0, 100L, 3, 100L), runs(metal, 100, Map.of("nugget", 2_000L), -1));

        // With everything in plenty, no change can be found by hand that saves an execution for the same materials.
        var random = new Random(5);
        for (int round = 0; round < 3_000; round++) {
            long times = 17 + random.nextInt(500);
            int large = 2 + random.nextInt(40);
            var two = recipes("1 goal = 1 part", "1 part = 1 ore", large + " part = " + large + " ore");
            var runs = runs(two, times, Map.of("ore", 10_000L), -1);
            long least = times / large + times % large;
            if (runs.getOrDefault(1, 0L) + runs.getOrDefault(2, 0L) > least) throw new AssertionError(times + " by " + large + ": " + runs);
        }
        System.out.println("thrift OK");
    }
}
