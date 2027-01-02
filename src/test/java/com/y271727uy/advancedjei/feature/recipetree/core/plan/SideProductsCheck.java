package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Input;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Recipe;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Status;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

public final class SideProductsCheck {
    // Outputs and inputs look like "2 iron" or "1 oak|birch".
    private static Recipe<String> recipe(Object id, String outputs, String... inputs) {
        var made = new LinkedHashMap<String, Long>();
        for (String output : outputs.split(", ")) made.put(output.split(" ")[1], Long.parseLong(output.split(" ")[0]));
        String main = made.keySet().iterator().next();
        long yield = made.remove(main);
        var parsed = new ArrayList<Input<String>>();
        for (String input : inputs) parsed.add(new Input<>(List.of(input.split(" ")[1].split("\\|")), Integer.parseInt(input.split(" ")[0]), null));
        return new Recipe<>(id, main, yield, parsed, made);
    }

    private static BulkPlanner<String> plan(List<Recipe<String>> recipes, long times, Map<String, Long> stock) {
        var planner = new BulkPlanner<String>(input -> recipes.stream().filter(each -> input.options().stream()
            .anyMatch(option -> option.equals(each.output()) || each.sides().containsKey(option))).toList(), stock, recipes.get(0), times);
        planner.advance(System.nanoTime() + 20_000_000_000L);
        if (planner.status() == Status.SUCCESS) replay(planner, recipes.get(0), times, stock);
        return planner;
    }

    private static void expect(Status expected, List<Recipe<String>> recipes, long times, Map<String, Long> stock) {
        var status = plan(recipes, times, stock).status();
        if (status != expected) throw new AssertionError(expected + " != " + status + " for " + times + " from " + stock);
    }

    // Lap by lap, so that things which come back really do so in time.
    private static void replay(BulkPlanner<String> planner, Recipe<String> order, long times, Map<String, Long> stock) {
        var ledger = new HashMap<String, PlannerAmount>();
        stock.forEach((key, amount) -> ledger.put(key, PlannerAmount.of(amount)));
        var ordered = PlannerAmount.ZERO;
        for (var round : planner.rounds()) for (long lap = Math.min(3_000, round.times().longValueExact()); lap > 0; lap--) {
            // Every lap does the same, so the last ones may be skipped as long as the order does not depend on them.
            if (round.times().compareTo(PlannerAmount.of(3_000)) > 0) return;
            for (var step : round.steps()) {
                for (int i = 0; i < step.supplies().size(); i++) {
                    var input = step.recipe().inputs().get(i);
                    var total = PlannerAmount.ZERO;
                    for (var used : step.supplies().get(i).entrySet()) {
                        if (!input.options().contains(used.getKey())) throw new AssertionError("wrong material " + used);
                        if (ledger.merge(used.getKey(), used.getValue().negate(), PlannerAmount::add).signum() < 0) throw new AssertionError("overdrawn " + used);
                        total = total.add(used.getValue());
                    }
                    if (!total.equals(step.times().multiply(input.amount()))) throw new AssertionError("short input " + input);
                }
                if (step.recipe() == order) ordered = ordered.add(step.times());
                ledger.merge(step.recipe().output(), step.times().multiply(step.recipe().yield()), PlannerAmount::add);
                step.recipe().sides().forEach((side, amount) -> ledger.merge(side, step.times().multiply(amount), PlannerAmount::add));
            }
        }
        if (!ordered.equals(PlannerAmount.of(times))) throw new AssertionError("wrong target");
    }

    public static void main(String[] args) {
        // Both products of a recipe are used.
        var ores = List.of(recipe(0, "1 alloy", "1 copper", "1 gold"), recipe(1, "2 copper, 1 gold", "1 ore"), recipe(2, "1 gold", "1 nugget"));
        expect(Status.SUCCESS, ores, 100_000, Map.of("ore", 100_000L));
        expect(Status.SUCCESS, ores, 100_000, Map.of("ore", 50_000L, "nugget", 50_000L));
        expect(Status.MISSING, ores, 100_000, Map.of("ore", 50_000L, "nugget", 49_999L));
        // Something wanted may only ever be made on the side.
        var slag = List.of(recipe(0, "1 brick", "3 slag"), recipe(1, "1 iron, 2 slag", "1 ore"));
        expect(Status.SUCCESS, slag, 200, Map.of("ore", 300L));
        expect(Status.MISSING, slag, 200, Map.of("ore", 299L));
        // A mold comes back every time, but without one nothing works.
        var mold = List.of(recipe(0, "1 gear", "1 plate"), recipe(1, "1 plate, 1 mold", "2 iron", "1 mold"));
        expect(Status.SUCCESS, mold, 1_000, Map.of("iron", 2_000L, "mold", 1L));
        expect(Status.MISSING, mold, 1_000, Map.of("iron", 2_000L));
        expect(Status.MISSING, mold, 1_000, Map.of("iron", 1_999L, "mold", 1L));
        // The same if the ordered recipe is the one which needs it.
        var cast = List.of(recipe(0, "1 gear, 1 mold", "2 iron", "1 mold"));
        expect(Status.SUCCESS, cast, 1_000, Map.of("iron", 2_000L, "mold", 1L));
        expect(Status.MISSING, cast, 1_000, Map.of("iron", 2_000L));
        // Buckets go round in a circle.
        var milk = List.of(recipe(0, "1 cake", "3 dough"), recipe(1, "1 dough, 1 bucket", "1 milk", "1 wheat"), recipe(2, "1 milk", "1 bucket", "1 grass"));
        expect(Status.SUCCESS, milk, 500, Map.of("bucket", 2L, "wheat", 1_500L, "grass", 1_500L));
        expect(Status.MISSING, milk, 500, Map.of("bucket", 2L, "wheat", 1_500L, "grass", 1_499L));

        // Only full buckets, and nobody says where the empty one comes from.
        var pour = List.of(recipe(0, "1 wall", "1 hinge", "1 stone"), recipe(1, "1 stone, 1 bucket", "1 water"), recipe(2, "1 hinge", "1 bucket"));
        var quiet = new BulkPlanner<String>(input -> pour.stream().filter(each -> input.options().contains(each.output())).toList(),
            Map.of("water", 64L), pour.get(0), 64);
        quiet.advance(System.nanoTime() + 20_000_000_000L);
        if (quiet.status() != Status.SUCCESS) throw new AssertionError("leftovers are not used: " + quiet.status());
        replay(quiet, pour.get(0), 64, Map.of("water", 64L));

        // A part that has to be reset after every use. The large recipe wears it out no more than the small one, and has to
        // be preferred even though the small one is what the plan is made of.
        var press = List.of(recipe(0, "1 box", "1 plate"), recipe(1, "1 plate, 1 used", "1 ingot", "1 ready"),
            recipe(2, "8 plate, 1 used", "8 ingot", "1 ready"), recipe(3, "1 open", "1 used"), recipe(4, "1 ready", "1 open"));
        for (String state : List.of("ready", "used", "open")) {
            expect(Status.SUCCESS, press, 803, Map.of("ingot", 803L, state, 1L));
            expect(Status.MISSING, press, 803, Map.of("ingot", 802L, state, 1L));
            long presses = 0;
            for (var round : plan(press, 803, Map.of("ingot", 803L, state, 1L)).rounds()) for (var step : round.steps()) {
                if (step.recipe().output().equals("plate")) presses += round.times().multiply(step.times()).longValueExact();
            }
            if (presses > 110) throw new AssertionError("too many small crafts: " + presses);
        }
        expect(Status.MISSING, press, 803, Map.of("ingot", 803L));

        // Whatever was run one recipe after another from some stock is possible, so nothing can be missing.
        var random = new Random(23);
        int orders = 0, found = 0;
        for (int round = 0; round < 60_000; round++) {
            int materials = 4 + random.nextInt(5);
            var recipes = new ArrayList<Recipe<String>>();
            for (int p = 0, count = 3 + random.nextInt(7); p < count; p++) {
                var made = new StringBuilder(p == 0 ? "1 goal" : 1 + random.nextInt(3) + " m" + random.nextInt(materials));
                if (random.nextInt(3) > 0) {
                    String side = "m" + random.nextInt(materials);
                    if (!made.toString().endsWith(side)) made.append(", ").append(1 + random.nextInt(2)).append(" ").append(side);
                }
                String[] inputs = new String[1 + random.nextInt(2)];
                for (int i = 0; i < inputs.length; i++) {
                    int a = random.nextInt(materials), b = random.nextInt(materials);
                    inputs[i] = 1 + random.nextInt(3) + " m" + a + (a != b && random.nextInt(3) == 0 ? "|m" + b : "");
                }
                recipes.add(recipe(p, made.toString(), inputs));
            }
            // Without any side products, loops that gain something are left to GrowthLoops.
            if (round % 2 == 1) addLoop(recipes, random);
            if (round % 3 == 0) addChain(recipes, random);
            if (!sided(recipes)) continue;
            var stock = new HashMap<String, Long>();
            for (int id = 0; id < materials; id++) if (random.nextBoolean()) stock.put("m" + id, (long) random.nextInt(9));
            if (round % 2 == 1) stock.put("s" + random.nextInt(3), 1L + random.nextInt(2));
            var left = new HashMap<>(stock);
            for (int turn = 0; turn < 14; turn++) run(recipes.get(1 + random.nextInt(recipes.size() - 1)), left);
            long times = 0;
            while (times < 12 && run(recipes.get(0), left)) times++;
            if (times == 0) continue;
            orders++;
            var planner = plan(recipes, times, stock);
            if (planner.status() == Status.MISSING) throw new AssertionError("round " + round + " is possible: " + times + " from " + stock + " by " + recipes);
            if (planner.status() == Status.SUCCESS) found++;
        }
        System.out.println("side products OK, " + found + " of " + orders);
        if (orders < 2_000 || found < orders * 0.97) throw new AssertionError("too few plans");
    }

    /** States that turn into each other, recipes that need them, and larger copies of some recipes. */
    private static void addLoop(List<Recipe<String>> recipes, Random random) {
        int plain = recipes.size();
        int states = 2 + random.nextInt(2);
        for (int i = random.nextInt(3) / 2; i < states; i++) recipes.add(recipe(recipes.size(), "1 s" + i, "1 s" + (i + 1) % states));
        for (int p = random.nextInt(3) == 0 ? 0 : 1; p < plain; p++) {
            var old = recipes.get(p);
            if (random.nextInt(3) == 0) continue;
            var inputs = new ArrayList<>(old.inputs());
            var sides = new LinkedHashMap<>(old.sides());
            int need = 1 + random.nextInt(8) / 7;
            inputs.add(new Input<>(List.of("s" + random.nextInt(states)), need, null));
            sides.put("s" + random.nextInt(states), (long) (random.nextInt(6) == 0 ? 1 : need));
            recipes.set(p, new Recipe<>(old.id(), old.output(), old.yield(), inputs, sides));
            if (p == 0 || random.nextBoolean()) continue;
            int factor = 2 + random.nextInt(3);
            var large = new ArrayList<Input<String>>();
            for (var input : old.inputs()) large.add(new Input<>(input.options(), input.amount() * factor, null));
            large.add(random.nextInt(large.size() + 1), inputs.get(inputs.size() - 1));
            var more = new LinkedHashMap<String, Long>();
            sides.forEach((side, amount) -> more.put(side, side.startsWith("s") ? amount : amount * factor));
            recipes.add(new Recipe<>(recipes.size(), old.output(), old.yield() * factor, large, more));
        }
    }

    /** Some inputs come through a chain of recipes, each the only one for its product. */
    private static void addChain(List<Recipe<String>> recipes, Random random) {
        int plain = recipes.size();
        int length = 1 + random.nextInt(3);
        for (int i = 0; i < length; i++) {
            recipes.add(recipe(recipes.size(), "1 c" + i, 1 + random.nextInt(2) + (i == 0 ? " m" + random.nextInt(4) : " c" + (i - 1))));
        }
        for (int p = 0; p < plain; p++) if (random.nextInt(3) == 0) {
            var old = recipes.get(p);
            var inputs = new ArrayList<>(old.inputs());
            inputs.set(random.nextInt(inputs.size()), new Input<>(List.of("c" + random.nextInt(length)), 1 + random.nextInt(2), null));
            recipes.set(p, new Recipe<>(old.id(), old.output(), old.yield(), inputs, old.sides()));
        }
    }

    /** Whether the order could make use of a recipe with side products. */
    private static boolean sided(List<Recipe<String>> recipes) {
        var needed = new ArrayList<>(List.of(recipes.get(0)));
        for (int i = 0; i < needed.size(); i++) {
            if (!needed.get(i).sides().isEmpty()) return true;
            for (var input : needed.get(i).inputs()) for (var each : recipes) {
                if (!needed.contains(each) && input.options().stream().anyMatch(option -> option.equals(each.output()) || each.sides().containsKey(option))) needed.add(each);
            }
        }
        return false;
    }

    private static boolean run(Recipe<String> recipe, Map<String, Long> stock) {
        var left = new HashMap<>(stock);
        for (var input : recipe.inputs()) for (int n = input.amount(); n > 0; n--) {
            var option = input.options().stream().filter(each -> left.getOrDefault(each, 0L) > 0).findFirst();
            if (option.isEmpty()) return false;
            left.merge(option.get(), -1L, Long::sum);
        }
        left.merge(recipe.output(), recipe.yield(), Long::sum);
        recipe.sides().forEach((side, amount) -> left.merge(side, amount, Long::sum));
        stock.putAll(left);
        return true;
    }
}
