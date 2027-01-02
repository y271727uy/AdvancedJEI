package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Input;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Recipe;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Status;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class GrowthLoopsCheck {
    // Written as output, yield, then inputs like "7 gem".
    private static Recipe<String> recipe(String output, int yield, String... inputs) {
        var parsed = new ArrayList<Input<String>>();
        for (String input : inputs) {
            String[] parts = input.split(" ");
            parsed.add(new Input<>(List.of(parts[1].split("\\|")), Integer.parseInt(parts[0]), null));
        }
        return new Recipe<>(new Object(), output, yield, parsed);
    }

    private static void expect(Status expected, boolean loops, long amount, Map<String, Long> stock, List<Recipe<String>> recipes)
        throws InterruptedException {
        var first = new BulkPlanner<String>(input -> recipes.stream().filter(each -> input.options().contains(each.output())).toList(),
            stock, recipes.get(0), amount);
        if (first.advance(System.nanoTime() + 10_000_000_000L) != Status.MISSING) throw new AssertionError("needed no loop");
        var growth = new GrowthLoops<>(first.known(), recipes.get(0), stock);
        if ((growth.possible() && growth.find(() -> {})) != loops) throw new AssertionError("loops found: " + !loops);
        if (!loops) return;
        var target = growth.rootLap() == null ? recipes.get(0) : growth.rootLap().recipe();
        long times = (amount + target.yield() - 1) / target.yield();
        var planner = new BulkPlanner<String>(growth::producing, stock, target, times);
        var status = planner.advance(System.nanoTime() + 10_000_000_000L);
        if (status != expected) throw new AssertionError(expected + " != " + status);
        if (status != Status.SUCCESS) return;
        // Every single craft of the loops must be payable, with the seeds kept until they are done.
        var laps = growth.laps();
        var ledger = new HashMap<>(stock);
        for (var step : planner.steps()) {
            for (var supply : step.supplies()) supply.forEach((key, used) -> take(ledger, key, used.longValueExact()));
            var lap = laps.get(step.recipe());
            if (lap != null) {
                var own = new HashMap<>(lap.seed());
                for (var run : lap.runs()) for (int i = 0; i < run.count(); i++) {
                    var part = lap.parts().get(run.part());
                    for (int k = 0; k < part.inside().size(); k++) {
                        if (part.inside().get(k) != null) take(own, part.inside().get(k), part.recipe().inputs().get(k).amount());
                    }
                    own.merge(part.recipe().output(), (long) part.recipe().yield(), Long::sum);
                }
                lap.seed().forEach((key, used) -> take(own, key, used));
                take(own, lap.recipe().output(), lap.recipe().yield());
            }
            ledger.merge(step.recipe().output(), step.times().longValueExact() * step.recipe().yield(), Long::sum);
        }
    }

    /** The loop lacks what it needs to get started, which is an order of its own. */
    private static void start(Status expected, long amount, Map<String, Long> stock, List<Recipe<String>> recipes) throws InterruptedException {
        var first = new BulkPlanner<String>(input -> recipes.stream().filter(each -> input.options().contains(each.output())).toList(), stock, recipes.get(0), amount);
        if (first.advance(System.nanoTime() + 10_000_000_000L) != Status.MISSING) throw new AssertionError("needed no loop");
        var growth = new GrowthLoops<>(first.known(), recipes.get(0), stock);
        if (!growth.possible()) {
            // Nothing can ever start it.
            if (expected != Status.MISSING) throw new AssertionError("no loop");
            return;
        }
        if (growth.find(() -> {})) throw new AssertionError("found a loop that cannot start");
        if (!growth.gains()) throw new AssertionError("does not know that it gains");
        var steps = new LoopOrder<>(first.known(), recipes.get(0), com.y271727uy.computatio.api.amount.PlannerAmount.of(amount), stock).solve(() -> {});
        if ((steps != null ? Status.SUCCESS : Status.MISSING) != expected) throw new AssertionError("not " + expected);
        if (steps == null) return;
        var ledger = new HashMap<>(stock);
        for (var step : steps) {
            for (var supply : step.supplies()) supply.forEach((key, used) -> take(ledger, key, used.longValueExact()));
            ledger.merge(step.recipe().output(), step.times().longValueExact() * step.recipe().yield(), Long::sum);
        }
        if (ledger.get(recipes.get(0).output()) != amount) throw new AssertionError("made " + ledger);
    }

    // Compared by instance like the materials of the game, so nothing here may depend on hashes.
    private static final class Material {}

    // What the search finds in a random book, written with positions instead of instances.
    private static String found(int seed) throws InterruptedException {
        var random = new java.util.Random(seed);
        var materials = new ArrayList<Material>();
        for (int i = 0; i < 8; i++) materials.add(new Material());
        var recipes = new ArrayList<Recipe<Material>>();
        for (int i = 0; i < 20; i++) {
            var inputs = new ArrayList<Input<Material>>();
            for (int k = 1 + random.nextInt(2); k > 0; k--) {
                inputs.add(new Input<>(List.of(materials.get(random.nextInt(8))), 1 + random.nextInt(2), null));
            }
            recipes.add(new Recipe<>(i, materials.get(i == 0 ? 0 : random.nextInt(8)), 1 + random.nextInt(4), inputs));
        }
        var stock = new java.util.LinkedHashMap<Material, Long>();
        for (var material : materials) if (random.nextInt(2) == 0) stock.put(material, 1L + random.nextInt(3));
        var planner = new BulkPlanner<Material>(input -> recipes.stream().filter(each -> input.options().contains(each.output())).toList(),
            stock, recipes.get(0), 1_000_000);
        planner.advance(System.nanoTime() + 10_000_000_000L);
        var growth = new GrowthLoops<>(planner.known(), recipes.get(0), stock);
        if (!growth.possible() || !growth.find(() -> {})) return "";
        var result = new StringBuilder();
        for (var input : planner.known().keySet()) for (var lap : growth.producing(input)) {
            var loop = growth.laps().get(lap);
            if (loop == null) continue;
            result.append(materials.indexOf(lap.output())).append('*').append(lap.yield()).append(loop.runs());
            for (var part : loop.parts()) result.append(recipes.indexOf(part.recipe())).append(',');
        }
        return result.toString();
    }

    private static void take(Map<String, Long> ledger, String key, long amount) {
        if (ledger.merge(key, -amount, Long::sum) < 0) throw new AssertionError("overdrawn " + key);
    }

    public static void main(String[] args) throws InterruptedException {
        var copy = recipe("template", 2, "1 template", "7 gem", "1 rock");
        // A template for each tool, with a single one in stock.
        var tools = List.of(recipe("tool", 1, "1 template", "1 ingot"), copy);
        expect(Status.SUCCESS, true, 10, Map.of("template", 1L, "gem", 63L, "rock", 9L, "ingot", 10L), tools);
        expect(Status.MISSING, true, 10, Map.of("template", 1L, "gem", 62L, "rock", 9L, "ingot", 10L), tools);
        expect(Status.MISSING, false, 10, Map.of("gem", 640L, "rock", 90L, "ingot", 10L), tools);

        // Two recipes that only gain together.
        var plants = List.of(recipe("bread", 1, "3 wheat"), recipe("seed", 3, "1 wheat"), recipe("wheat", 1, "1 seed", "1 water"));
        expect(Status.SUCCESS, true, 20, Map.of("wheat", 1L, "water", 500L), plants);
        expect(Status.SUCCESS, true, 20, Map.of("seed", 1L, "water", 500L), plants);

        // Ordering part of a loop.
        expect(Status.SUCCESS, true, 50, Map.of("seed", 1L, "water", 500L), List.of(plants.get(2), plants.get(1)));

        // Self-multiplying recipe that requires its own output in two separate strict slots.
        var pairSeed = List.of(recipe("use", 1, "1 cell"), recipe("cell", 3, "1 cell", "1 cell", "2 energy"));
        expect(Status.SUCCESS, true, 10, Map.of("cell", 2L, "energy", 16L), pairSeed);
        expect(Status.MISSING, true, 10, Map.of("cell", 2L, "energy", 15L), pairSeed);
        // Self-multiplying recipe with one strict self slot and one flexible slot accepting self or an outside item.
        var flexSeed = List.of(recipe("use", 1, "1 cell"), recipe("cell", 2, "1 cell", "1 cell|catalyst"));
        expect(Status.SUCCESS, true, 10, Map.of("cell", 1L, "catalyst", 9L), flexSeed);
        expect(Status.MISSING, true, 10, Map.of("cell", 1L, "catalyst", 8L), flexSeed);

        // Packing and unpacking gains nothing.
        expect(Status.MISSING, false, 5, Map.of("block", 1L), List.of(recipe("tool", 1, "3 ingot"),
            recipe("ingot", 9, "1 block"), recipe("block", 1, "9 ingot")));
        // The same book gives the same loops every time.
        int books = 0;
        for (int seed = 0; seed < 100; seed++) {
            String first = found(seed);
            if (!first.isEmpty()) books++;
            for (int i = 0; i < 4; i++) if (!found(seed).equals(first)) throw new AssertionError("loops of book " + seed + " vary");
        }
        if (books < 20) throw new AssertionError("only " + books + " books with loops");
        // The first template has to be made, from the very gems that the copies need.
        var starter = recipe("template", 1, "5 gem", "1 book");
        var made = List.of(tools.get(0), copy, starter);
        start(Status.SUCCESS, 10, Map.of("gem", 68L, "rock", 9L, "ingot", 10L, "book", 1L), made);
        start(Status.MISSING, 10, Map.of("gem", 67L, "rock", 9L, "ingot", 10L, "book", 1L), made);
        start(Status.MISSING, 10, Map.of("gem", 68L, "rock", 9L, "ingot", 10L), made);
        System.out.println("growth loops OK");
    }
}
