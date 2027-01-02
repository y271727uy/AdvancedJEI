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

/** Orders for which the stock is exactly enough, with recipes in several batch sizes. */
public final class MendingCheck {
    private static final long[] YIELDS = {1, 3, 5, 7};

    public static void main(String[] args) {
        int solved = 0, orders = 0, large = 0;
        for (int round = 0; round < 1_500; round++) {
            var random = new Random(round);
            boolean big = round % 50 == 0;
            int width = 4 + random.nextInt(5), layers = big ? 20 + random.nextInt(20) : 1 + random.nextInt(6);
            var recipes = network(random, width, layers);
            long times = 1 + random.nextInt(big ? 20 : 500);
            var stock = mixture(random, recipes, times);
            if (stock == null) continue;
            orders++;
            if (answer(round, recipes, times, stock) == Status.SUCCESS) {
                solved++;
                if (big) large++;
            }
            // More than any plan can count on must not matter either.
            if (round % 10 == 0) {
                stock.replaceAll((material, amount) -> Long.MAX_VALUE);
                if (answer(round, recipes, times, stock) != Status.SUCCESS) throw new AssertionError("round " + round + " has plenty");
                if (answer(round, recipes, 1L << 45, stock) == Status.RUNNING) throw new AssertionError();
            }
        }
        if (solved < orders * 0.97) throw new AssertionError("only " + solved + " of " + orders);
        System.out.println("mending OK, " + solved + " of " + orders + ", large ones " + large);
    }

    private static Status answer(int round, List<Recipe<String>> recipes, long times, Map<String, Long> stock) {
        var planner = new BulkPlanner<String>(input -> recipes.stream().filter(recipe -> input.options().contains(recipe.output())).toList(),
            stock, recipes.get(0), times);
        var status = planner.advance(Long.MAX_VALUE + System.nanoTime());
        if (status == Status.MISSING && times < 1L << 45) throw new AssertionError("round " + round + " is possible");
        if (status == Status.SUCCESS) replay(round, planner, times, stock);
        return status;
    }

    private static List<Recipe<String>> network(Random random, int width, int layers) {
        var recipes = new ArrayList<Recipe<String>>();
        var order = new ArrayList<Input<String>>();
        for (int i = 0; i < width; i++) order.add(new Input<>(List.of(layers + "-" + i), 1, null));
        recipes.add(new Recipe<>(0, "order", 1, order));
        for (int layer = layers; layer > 0; layer--) for (int i = 0; i < width; i++) for (long yield : YIELDS) {
            if (yield > 1 && random.nextInt(4) == 0) continue;
            var inputs = new ArrayList<Input<String>>();
            for (int k = 0; k < 2; k++) {
                var options = new ArrayList<String>();
                for (int count = random.nextInt(3) == 0 ? 3 : 1; count > 0; count--) {
                    String option = layer - 1 + "-" + random.nextInt(width);
                    if (!options.contains(option)) options.add(option);
                }
                inputs.add(new Input<>(options, (int) yield, null));
            }
            recipes.add(new Recipe<>(recipes.size(), layer + "-" + i, yield, inputs));
        }
        // Something that can be packed and unpacked again.
        if (random.nextBoolean()) {
            recipes.add(new Recipe<>(recipes.size(), "block", 1, List.of(new Input<>(List.of("0-0"), 9, null))));
            recipes.add(new Recipe<>(recipes.size(), "0-0", 9, List.of(new Input<>(List.of("block"), 1, null))));
        }
        return recipes;
    }

    /** What a random mixture of recipes takes. Recipes are sorted such that products come before their ingredients. */
    private static Map<String, Long> mixture(Random random, List<Recipe<String>> recipes, long times) {
        var need = new HashMap<String, Long>();
        for (var input : recipes.get(0).inputs()) need.merge(input.options().get(0), times, Long::sum);
        for (int p = 1; p < recipes.size(); p++) {
            String output = recipes.get(p).output();
            if (output.equals("block") || output.startsWith("0-")) break;
            if (recipes.get(p - 1).output().equals(output)) continue;
            var makers = new ArrayList<Recipe<String>>();
            for (var recipe : recipes) if (recipe.output().equals(output)) makers.add(recipe);
            long left = need.getOrDefault(output, 0L);
            need.remove(output);
            if (left > 1L << 32) return null;
            while (left > 0) {
                var maker = makers.get(random.nextInt(makers.size()));
                long runs = 1 + (long) (random.nextDouble() * (left / maker.yield()));
                left -= runs * maker.yield();
                for (var input : maker.inputs()) {
                    long rest = runs * input.amount();
                    for (String option : input.options()) {
                        long part = option.equals(input.options().get(input.options().size() - 1)) ? rest : (long) (random.nextDouble() * rest);
                        rest -= part;
                        need.merge(option, part, Long::sum);
                    }
                }
            }
        }
        boolean packs = recipes.stream().anyMatch(recipe -> recipe.output().equals("block"));
        if (packs && need.containsKey("0-0") && random.nextBoolean()) {
            long amount = need.remove("0-0");
            need.put("block", (amount + 8) / 9);
        }
        return need;
    }

    private static void replay(int round, BulkPlanner<String> planner, long times, Map<String, Long> stock) {
        var ledger = new HashMap<String, PlannerAmount>();
        stock.forEach((material, amount) -> ledger.put(material, PlannerAmount.of(amount)));
        for (var step : planner.steps()) {
            for (int i = 0; i < step.supplies().size(); i++) {
                var input = step.recipe().inputs().get(i);
                var given = PlannerAmount.ZERO;
                for (var supply : step.supplies().get(i).entrySet()) {
                    if (!input.options().contains(supply.getKey())) throw new AssertionError("round " + round + " takes something else");
                    given = given.add(supply.getValue());
                    var left = ledger.getOrDefault(supply.getKey(), PlannerAmount.ZERO).subtract(supply.getValue());
                    if (left.signum() < 0) throw new AssertionError("round " + round + " lacks " + supply.getKey());
                    ledger.put(supply.getKey(), left);
                }
                if (!given.equals(step.times().multiply(input.amount()))) throw new AssertionError("round " + round + " takes a wrong amount");
            }
            ledger.merge(step.recipe().output(), step.times().multiply(step.recipe().yield()), PlannerAmount::add);
        }
        if (!ledger.getOrDefault("order", PlannerAmount.ZERO).equals(PlannerAmount.of(times))) throw new AssertionError("round " + round + " makes too few");
    }
}
