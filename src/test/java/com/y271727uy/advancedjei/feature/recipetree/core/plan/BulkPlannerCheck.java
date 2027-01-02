package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Input;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Recipe;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Status;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class BulkPlannerCheck {
    private final List<Recipe<String>> recipes = new ArrayList<>();

    // Inputs look like "2 iron" or "1 oak|birch".
    private BulkPlannerCheck recipe(String output, long yield, String... inputs) {
        var parsed = new ArrayList<Input<String>>();
        for (String input : inputs) {
            String[] parts = input.split(" ");
            parsed.add(new Input<>(List.of(parts[1].split("\\|")), Integer.parseInt(parts[0]), null));
        }
        recipes.add(new Recipe<>(recipes.size(), output, yield, parsed));
        return this;
    }

    private BulkPlanner<String> planner(long times, Map<String, Long> stock) {
        return new BulkPlanner<>(input -> recipes.stream()
            .filter(recipe -> input.options().contains(recipe.output())).toList(), stock, recipes.get(0), times);
    }

    private void expect(Status expected, long times, Map<String, Long> stock) {
        var planner = planner(times, stock);
        Status status = planner.advance(Long.MAX_VALUE + System.nanoTime());
        if (status != expected) throw new AssertionError(expected + " != " + status);
        if (status == Status.SUCCESS) replay(planner, times, stock);
    }

    // Every step must be payable from the original stock and earlier steps.
    private void replay(BulkPlanner<String> planner, long times, Map<String, Long> stock) {
        var ledger = new HashMap<String, PlannerAmount>();
        stock.forEach((key, amount) -> ledger.put(key, PlannerAmount.of(amount)));
        for (var step : planner.steps()) {
            for (int i = 0; i < step.supplies().size(); i++) {
                Input<String> input = step.recipe().inputs().get(i);
                var total = PlannerAmount.ZERO;
                for (var used : step.supplies().get(i).entrySet()) {
                    if (!input.options().contains(used.getKey())) throw new AssertionError("wrong material " + used);
                    if (ledger.merge(used.getKey(), used.getValue().negate(), PlannerAmount::add).signum() < 0) throw new AssertionError("overdrawn " + used);
                    total = total.add(used.getValue());
                }
                if (!total.equals(step.times().multiply(input.amount()))) throw new AssertionError("short input " + input);
            }
            ledger.merge(step.recipe().output(), step.times().multiply(step.recipe().yield()), PlannerAmount::add);
        }
        var last = planner.steps().get(planner.steps().size() - 1);
        if (last.recipe() != recipes.get(0) || !last.times().equals(PlannerAmount.of(times))) throw new AssertionError("wrong target");
    }

    public static void main(String[] args) {
        // Products in between may exceed a long. That neither hides a shortage nor another route.
        long giga = 1_000_000_000L;
        var deep = new BulkPlannerCheck().recipe("goal", 1, "1 part").recipe("part", 1, "1 c20").recipe("part", 1, "1 iron");
        for (int i = 1; i <= 20; i++) deep.recipe("c" + i, 1, "9 " + (i == 1 ? "c0" : "c" + (i - 1)));
        deep.expect(Status.MISSING, 5 * giga, Map.of("c0", 70 * giga));
        deep.expect(Status.SUCCESS, 5 * giga, Map.of("c0", 70 * giga, "iron", 5 * giga));
        deep.expect(Status.SUCCESS, 5 * giga, Map.of("c10", 3_486_784_401L, "iron", 5 * giga - 1));
        var wide = new BulkPlannerCheck().recipe("goal", 1, "1000000 dust").recipe("dust", 1000, "1 crumb")
            .recipe("crumb", 1000, "1 rock").recipe("rock", 1000, "1 boulder").recipe("boulder", 1000, "1 cliff");
        wide.expect(Status.SUCCESS, 50_000 * giga, Map.of("cliff", 50_000_000L));
        wide.expect(Status.MISSING, 50_000 * giga, Map.of("cliff", 49_999_999L));

        // Large orders cost the same as small ones.
        var chain = new BulkPlannerCheck().recipe("sign", 3, "6 planks", "1 stick").recipe("stick", 4, "2 planks")
            .recipe("planks", 4, "1 log");
        chain.expect(Status.SUCCESS, 1, Map.of("log", 2L));
        chain.expect(Status.SUCCESS, 100_000, Map.of("log", 162_500L));
        chain.expect(Status.MISSING, 100_000, Map.of("log", 162_499L));

        // The first target must not use up what the second one needs, and routes may be mixed.
        var mixed = new BulkPlannerCheck().recipe("lamp", 1, "1 core", "1 gem").recipe("core", 1, "1 gem").recipe("core", 1, "1 dust");
        mixed.expect(Status.SUCCESS, 3, Map.of("gem", 4L, "dust", 2L));
        mixed.expect(Status.MISSING, 3, Map.of("gem", 4L, "dust", 1L));

        // Separate single-option ports for the same material must combine in the LP column rather than overwrite each other.
        var duplicatePorts = new BulkPlannerCheck()
            .recipe("goal", 1, "1 part", "1 gem", "1 gem")
            .recipe("part", 1, "1 gem")
            .recipe("part", 1, "1 dust");
        duplicatePorts.expect(Status.SUCCESS, 10_000, Map.of("gem", 24_000L, "dust", 6_000L));
        duplicatePorts.expect(Status.MISSING, 10_000, Map.of("gem", 23_999L, "dust", 6_000L));

        // Reversible packing/unpacking present alongside mixed competing routes (tests LP cycle canceling).
        var reversibleMix = new BulkPlannerCheck()
            .recipe("goal", 1, "1 plate", "1 frame")
            .recipe("plate", 1, "3 ingot")
            .recipe("plate", 1, "2 dust")
            .recipe("frame", 1, "1 block")
            .recipe("block", 1, "9 ingot")
            .recipe("ingot", 9, "1 block");
        reversibleMix.expect(Status.SUCCESS, 10_000, Map.of("block", 11_000L, "ingot", 6_000L, "dust", 10_000L));
        reversibleMix.expect(Status.MISSING, 10_000, Map.of("block", 11_000L, "ingot", 5_999L, "dust", 10_000L));

        // Tight raw-material competition between flexible tag slots and downstream strict raw inputs.
        var hardReserve = new BulkPlannerCheck()
            .recipe("goal", 1, "3 a|b|c", "2 a|b|c", "4 a", "1 b")
            .recipe("c", 1, "1 ore");
        hardReserve.expect(Status.SUCCESS, 100, Map.of("a", 400L, "b", 350L, "ore", 250L));
        hardReserve.expect(Status.MISSING, 100, Map.of("a", 399L, "b", 900L, "ore", 900L));

        // The only valid split of a large order is found exactly.
        mixed.expect(Status.SUCCESS, 9_999, Map.of("gem", 14_321L, "dust", 5_677L));

        // Interchangeable materials leave the scarce one for the input that insists on it.
        var tags = new BulkPlannerCheck().recipe("box", 1, "2 oak|birch", "1 oak");
        tags.expect(Status.SUCCESS, 2, Map.of("oak", 3L, "birch", 3L));
        tags.expect(Status.MISSING, 2, Map.of("oak", 1L, "birch", 9L));

        // Reversible recipes neither loop nor create material.
        var blocks = new BulkPlannerCheck().recipe("tool", 1, "3 ingot").recipe("ingot", 9, "1 block").recipe("block", 1, "9 ingot");
        blocks.expect(Status.SUCCESS, 3, Map.of("block", 1L));
        blocks.expect(Status.MISSING, 4, Map.of("block", 1L));
        blocks.expect(Status.MISSING, 1, Map.of());

        // Shared parts are added up once, so depth does not multiply the work.
        var shared = new BulkPlannerCheck().recipe("top", 1, "1 a0");
        for (int i = 0; i < 40; i++) {
            shared.recipe("a" + i, 1, "1 b" + i, "1 c" + i).recipe("b" + i, 1, "1 a" + (i + 1)).recipe("c" + i, 1, "1 a" + (i + 1));
        }
        shared.expect(Status.SUCCESS, 1, Map.of("a40", 1L << 40));

        // Many parts compete for the same few materials, with one of each to spare.
        var random = new java.util.Random(5);
        for (int round = 0; round < 40; round++) {
            var busy = new BulkPlannerCheck();
            String[] parts = new String[12];
            for (int i = 0; i < parts.length; i++) parts[i] = "1 p" + i;
            busy.recipe("machine", 1, parts);
            var stock = new HashMap<String, Long>();
            for (int i = 0; i < parts.length; i++) {
                long left = 100_000;
                for (int route = 0; route < 3; route++) {
                    int first = random.nextInt(6), second = 6 + random.nextInt(6), amount = 1 + random.nextInt(4);
                    busy.recipe("p" + i, 1, amount + " m" + first, "1 m" + second + "|m" + (6 + random.nextInt(6)));
                    long part = route == 2 ? left : random.nextInt((int) left + 1);
                    left -= part;
                    stock.merge("m" + first, part * amount, Long::sum);
                    stock.merge("m" + second, part, Long::sum);
                }
            }
            stock.replaceAll((material, amount) -> amount + 1);
            busy.expect(Status.SUCCESS, 100_000, stock);
        }

        // A network of 3000 recipes in layers, where the stock fits one particular mix of routes.
        var network = new BulkPlannerCheck();
        int width = 100, depth = 10;
        String[] tops = new String[20];
        for (int i = 0; i < tops.length; i++) tops[i] = "1 n0_" + i;
        network.recipe("network", 1, tops);
        long[] needed = new long[width];
        java.util.Arrays.fill(needed, 0, tops.length, 1_000_000);
        for (int layer = 0; layer < depth; layer++) {
            long[] below = new long[width];
            for (int i = 0; i < width; i++) for (int route = 0; route < 3; route++) {
                int a = random.nextInt(width), b = (a + 1 + random.nextInt(width - 1)) % width;
                network.recipe("n" + layer + "_" + i, 2, "1 n" + (layer + 1) + "_" + a, "1 n" + (layer + 1) + "_" + b);
                long times = (needed[i] / 3 + 2) / 2 + 1;
                below[a] += times;
                below[b] += times;
            }
            needed = below;
        }
        var mines = new HashMap<String, Long>();
        for (int i = 0; i < width; i++) mines.put("n" + depth + "_" + i, needed[i]);
        var makers = new HashMap<String, List<Recipe<String>>>();
        for (var recipe : network.recipes) makers.computeIfAbsent(recipe.output(), key -> new ArrayList<>()).add(recipe);
        var large = new BulkPlanner<String>(input -> makers.getOrDefault(input.options().get(0), List.of()),
            mines, network.recipes.get(0), 1_000_000);
        if (large.advance(System.nanoTime() + 60_000_000_000L) != Status.SUCCESS) throw new AssertionError("network: " + large.status());
        network.replay(large, 1_000_000, mines);

        // Every layer has larger batches from other materials. They hardly fit together, and the stock leaves no room, so
        // only the single ones work out. With so many equal choices, weighing routes also has to get past a standstill.
        var tight = new BulkPlannerCheck();
        int across = 32, down = 20;
        long[] batch = {1, 3, 5, 7, 11, 13, 17, 19};
        tight.recipe("tower", 1, java.util.stream.IntStream.range(0, across).mapToObj(i -> "1 t0_" + i).toArray(String[]::new));
        for (int layer = 0; layer < down; layer++) for (int i = 0; i < across; i++) for (int route = 0; route < batch.length; route++) {
            tight.recipe("t" + layer + "_" + i, batch[route], batch[route] + " t" + (layer + 1) + "_" + (i + route) % across,
                batch[route] + " t" + (layer + 1) + "_" + (i + route + 1) % across);
        }
        var routes = new HashMap<String, List<Recipe<String>>>();
        for (var recipe : tight.recipes) routes.computeIfAbsent(recipe.output(), key -> new ArrayList<>()).add(recipe);
        var ground = new HashMap<String, Long>();
        for (int i = 0; i < across; i++) ground.put("t" + down + "_" + i, 257L << down);
        for (var expected : List.of(Status.SUCCESS, Status.MISSING)) {
            var tower = new BulkPlanner<String>(input -> routes.getOrDefault(input.options().get(0), List.of()),
                ground, tight.recipes.get(0), 257, 20_000);
            if (tower.advance(System.nanoTime() + 60_000_000_000L) != expected) throw new AssertionError("tower: " + tower.status());
            if (expected == Status.SUCCESS) tight.replay(tower, 257, ground);
            ground.merge("t" + down + "_0", -1L, Long::sum);
        }

        // More planks than fit into a long, and an amount beyond every limit, which is refused.
        chain.expect(Status.SUCCESS, Long.MAX_VALUE / 4, Map.of("log", Long.MAX_VALUE));
        var endless = new BulkPlannerCheck().recipe("goal", 1, "1 e400");
        for (int i = 1; i <= 400; i++) endless.recipe("e" + i, 1, "9 e" + (i - 1));
        endless.expect(Status.LIMIT, 1, Map.of("e0", Long.MAX_VALUE));

        // A mold counts as many uses. One is enough, also when the rest of the materials has to be split.
        var mold = new BulkPlannerCheck().recipe("goal", 1, "2 plate|sheet", "1 mold").recipe("mold", 1L << 44, "1 clay", "3 iron")
            .recipe("plate", 1, "1 iron", "1 mold").recipe("sheet", 2, "3 tin", "1 mold");
        mold.expect(Status.SUCCESS, 5 * giga, Map.of("clay", 1L, "iron", 6 * giga + 3, "tin", 6 * giga));
        mold.expect(Status.MISSING, 5 * giga, Map.of("clay", 1L, "iron", 6 * giga + 2, "tin", 6 * giga));
        mold.expect(Status.MISSING, 5 * giga, Map.of("iron", 20 * giga));

        // One gem short, however the parts are split between the two machines. No split has to be tried to know that.
        var twoWays = new BulkPlannerCheck().recipe("goal", 1, "1 part").recipe("part", 2, "1 plate", "1 gem")
            .recipe("part", 1, "1 dust", "1 gem").recipe("plate", 1, "1 part", "1 dust");
        twoWays.expect(Status.MISSING, 1_000_000, Map.of("part", 21L, "dust", 2_000_000L, "gem", 999_978L));
        // Unless a recipe was not looked up, as it might help.
        var unread = new BulkPlanner<String>(input -> twoWays.recipes.stream().filter(recipe -> input.options().contains(recipe.output())).toList(),
            Map.of("part", 21L, "dust", 2_000_000L, "gem", 999_978L), twoWays.recipes.get(0), 1_000_000, 2);
        if (unread.advance(System.nanoTime() + 10_000_000_000L) != Status.LIMIT) throw new AssertionError("knows too much: " + unread.status());

        // Rods come back as plates and yield even more rods, which no route without a loop can make use of. There is no
        // plate or rod to begin with, so it is not a loop which could run on its own either.
        var scrap = new BulkPlannerCheck().recipe("goal", 1, "3 plate", "1 rod").recipe("plate", 1, "2 rod|ore").recipe("rod", 3, "1 plate");
        var ore = Map.of("ore", 11_474L);
        var need = scrap.planner(2_466, ore);
        if (need.advance(System.nanoTime() + 10_000_000_000L) != Status.SUCCESS || !need.makeshift()) throw new AssertionError("scrap: " + need.status());
        scrap.replay(need, 2_466, ore);
        // Not if the player wants no plates made from rods.
        var pure = new BulkPlanner<String>(input -> scrap.recipes.stream().filter(recipe -> input.options().contains(recipe.output())
            && !(input.options().size() > 1 && recipe.output().equals("rod"))).toList(), ore, scrap.recipes.get(0), 2_466);
        if (pure.advance(System.nanoTime() + 10_000_000_000L) == Status.SUCCESS) throw new AssertionError("ignored a choice of the player");

        // Stopping at every deadline check gives the same answer, also when routes have to be split.
        var paused = mixed.planner(3, Map.of("gem", 4L, "dust", 2L));
        int slices = 0;
        while (paused.advance(System.nanoTime()) == Status.RUNNING) slices++;
        if (paused.status() != Status.SUCCESS || slices == 0) throw new AssertionError("pause changed the answer");
        mixed.replay(paused, 3, Map.of("gem", 4L, "dust", 2L));

        // Once prepared, the rest runs elsewhere and never asks the recipe book again.
        var owner = Thread.currentThread();
        var stock = Map.of("gem", 14_321L, "dust", 5_677L);
        var moved = new BulkPlanner<String>(input -> {
            if (Thread.currentThread() != owner) throw new AssertionError("recipe book used by the worker");
            return mixed.recipes.stream().filter(recipe -> input.options().contains(recipe.output())).toList();
        }, stock, mixed.recipes.get(0), 9_999);
        while (!moved.prepare(System.nanoTime())) Thread.onSpinWait();
        if (moved.status() != Status.RUNNING) throw new AssertionError("nothing left for the worker");
        var answer = java.util.concurrent.CompletableFuture.supplyAsync(() -> moved.advance(System.nanoTime() + 10_000_000_000L));
        if (answer.join() != Status.SUCCESS) throw new AssertionError("worker found no plan");
        mixed.replay(moved, 9_999, stock);
    }
}
