package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Input;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Recipe;
import com.y271727uy.computatio.api.cycle.CycleBudget;
import com.y271727uy.computatio.api.cycle.CycleBudgetExhaustedException;
import com.y271727uy.computatio.api.cycle.CycleCheck;
import com.y271727uy.computatio.api.cycle.CycleLimits;
import com.y271727uy.computatio.api.cycle.CycleProblem;
import com.y271727uy.computatio.api.cycle.CycleStatus;
import com.y271727uy.computatio.api.graph.Graphs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds recipes which multiply a material by feeding it back, such as copying a template. BulkPlanner never lets a
 * recipe feed itself. So one lap of such a loop becomes a single recipe that takes the outside materials and yields
 * the net gain. What the loop needs to get started has to be in stock, and is still there after every lap.
 */
public final class GrowthLoops<K> {
    /** Run {@code part} {@code count} times in a row. */
    public record Run(int part, int count) {}

    /** {@code inside[i]} is the loop's own material for input i. If null, {@code outside[i]} is an input of the lap. */
    public record Part<K>(Recipe<K> recipe, int times, List<K> inside, int[] outside) {}

    public record Lap<K>(Recipe<K> recipe, List<Part<K>> parts, List<Run> runs, Map<K, Long> seed, int length) {}

    private static final CycleLimits LIMITS = new CycleLimits(64, 128, 4096, 512, 64, 8L << 20);
    private static final long MAX_NANOS = 500_000_000L;
    private static final int MAX_VARIANTS = 128;
    private static final int MAX_GOALS = 16;
    private static final int MAX_LAP = 256;
    // More than this is never needed to get started.
    private static final long MAX_SEED = 64;

    // A recipe with its flexible inputs settled as far as the loop is concerned. Null means an outside material.
    private record Variant<K>(Recipe<K> recipe, List<K> inside) {}

    private final Map<Input<K>, List<Recipe<K>>> known;
    private final Recipe<K> root;
    private final Map<K, Long> stock;
    // Inputs of laps are partial copies of real ones.
    private final Map<Input<K>, Input<K>> origins = new IdentityHashMap<>();
    private final List<Lap<K>> laps = new ArrayList<>();
    private final Map<Lap<K>, Set<Recipe<K>>> makers = new IdentityHashMap<>();
    private Lap<K> rootLap;
    // Recipes whose inputs can all be had somehow, and the groups of materials which lead back to themselves.
    private final List<Recipe<K>> usable = new ArrayList<>();
    private final Set<K> reachable = new HashSet<>();
    private final List<Set<K>> groups = new ArrayList<>();

    /** {@code known} is every answer of the recipe book so far. */
    public GrowthLoops(Map<Input<K>, List<Recipe<K>>> known, Recipe<K> root, Map<K, Long> stock) {
        this.known = known;
        this.root = root;
        this.stock = stock;
    }

    /** Quick check whether {@link #find} has anything to look at. */
    public boolean possible() {
        Set<Recipe<K>> recipes = Collections.newSetFromMap(new IdentityHashMap<>());
        var waiting = new ArrayList<Recipe<K>>();
        recipes.add(root);
        waiting.add(root);
        for (var each : known.values()) for (var recipe : each) if (recipes.add(recipe)) waiting.add(recipe);
        stock.forEach((key, held) -> { if (held > 0) reachable.add(key); });
        for (int before = -1; before != usable.size(); ) {
            before = usable.size();
            waiting.removeIf(recipe -> {
                for (var input : recipe.inputs()) if (input.options().stream().noneMatch(reachable::contains)) return false;
                reachable.add(recipe.output());
                return usable.add(recipe);
            });
        }
        var uses = new LinkedHashMap<K, Set<K>>();
        for (var recipe : usable) for (var input : recipe.inputs()) for (K option : input.options()) {
            if (reachable.contains(option)) uses.computeIfAbsent(option, key -> new LinkedHashSet<>()).add(recipe.output());
        }
        for (var group : Graphs.stronglyConnectedComponents(uses.keySet(), (K key) -> uses.getOrDefault(key, Set.of()))) {
            K first = group.get(0);
            if (group.size() == 1 && !uses.getOrDefault(first, Set.of()).contains(first)) continue;
            if (group.stream().anyMatch(member -> stock.getOrDefault(member, 0L) > 0)) groups.add(new LinkedHashSet<>(group));
        }
        return !groups.isEmpty();
    }

    /** The recipe as a loop of its own if it insists on its own output and more comes back, otherwise null. */
    public static <K> Lap<K> self(Recipe<K> recipe, Map<K, Long> stock) {
        var own = List.of(recipe.output());
        var inside = new ArrayList<K>();
        for (var input : recipe.inputs()) inside.add(input.options().equals(own) ? recipe.output() : null);
        if (Collections.frequency(inside, null) == inside.size()) return null;
        return new GrowthLoops<>(Map.of(), recipe, stock).lap(List.of(new Variant<>(recipe, inside)), List.of(0), recipe.output());
    }

    /** All loops found, by their combined recipe. */
    public Map<Recipe<K>, Lap<K>> laps() {
        var result = new IdentityHashMap<Recipe<K>, Lap<K>>();
        for (var lap : laps) result.put(lap.recipe(), lap);
        return result;
    }

    /** The loop which multiplies the ordered material, or null. */
    public Lap<K> rootLap() { return rootLap; }

    /** The recipe book including the loops. */
    public List<Recipe<K>> producing(Input<K> input) {
        var origin = origins.getOrDefault(input, input);
        var producers = known.getOrDefault(origin, List.of());
        var result = new ArrayList<Recipe<K>>();
        for (var recipe : producers) if (input.options().contains(recipe.output())) result.add(recipe);
        for (var lap : laps) {
            // Respect recipes which the player has ruled out for this input.
            if (lap != rootLap && input.options().contains(lap.recipe().output())
                && producers.stream().anyMatch(makers.get(lap)::contains)) result.add(lap.recipe());
        }
        return result;
    }

    /** False if there is nothing to gain. Call {@link #possible} first. */
    public boolean find(CycleCheck check) throws InterruptedException {
        var budget = CycleBudget.of(check, CycleBudget.DEFAULT_MAX_WORK, MAX_NANOS, System::nanoTime);
        int goals = 0;
        for (var members : groups) {
            check.checkpoint();
            // Recipes which multiply their own output. Everything else they need counts as an outside material.
            for (var recipe : usable) if (members.contains(recipe.output())) {
                var inside = new ArrayList<K>();
                for (var input : recipe.inputs()) {
                    boolean own = !inside.contains(recipe.output()) && input.options().contains(recipe.output());
                    inside.add(own ? recipe.output() : null);
                }
                if (inside.contains(recipe.output())) offer(lap(List.of(new Variant<>(recipe, inside)), List.of(0), recipe.output()));
            }

            var variants = new ArrayList<Variant<K>>();
            for (var recipe : usable) if (members.contains(recipe.output()) && !settle(recipe, members, variants)) break;
            if (variants.isEmpty() || variants.size() > MAX_VARIANTS || members.size() == 1 && variants.size() == 1) continue;
            var wanted = new LinkedHashSet<K>();
            if (members.contains(root.output())) wanted.add(root.output());
            for (var recipe : usable) if (recipe == root || !members.contains(recipe.output())) {
                for (var input : recipe.inputs()) for (K option : input.options()) if (members.contains(option)) wanted.add(option);
            }
            for (K goal : wanted) {
                if (++goals > MAX_GOALS) return !laps.isEmpty();
                // The player ordered this very recipe, so others may not make the goal.
                var allowed = goal.equals(root.output()) ? variants.stream()
                    .filter(each -> each.recipe() == root || !each.recipe().output().equals(goal)).toList() : variants;
                var order = solve(allowed, members, goal, budget);
                if (order != null) offer(lap(allowed, order, goal));
            }
        }
        return !laps.isEmpty();
    }

    private void offer(Lap<K> lap) {
        if (lap == null) return;
        K goal = lap.recipe().output();
        Set<Recipe<K>> own = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var part : lap.parts()) if (part.recipe().output().equals(goal)) own.add(part.recipe());
        if (goal.equals(root.output())) {
            if (rootLap != null || !own.contains(root)) return;
            rootLap = lap;
        }
        laps.add(lap);
        makers.put(lap, own);
    }

    // Every way to choose between the loop's materials and outside ones. False if there are too many.
    private boolean settle(Recipe<K> recipe, Set<K> members, List<Variant<K>> result) {
        List<List<K>> partial = new ArrayList<>();
        partial.add(List.of());
        for (var input : recipe.inputs()) {
            var choices = new ArrayList<K>();
            boolean outside = false;
            for (K option : input.options()) {
                if (members.contains(option)) choices.add(option);
                else outside |= reachable.contains(option);
            }
            if (outside) choices.add(null);
            var next = new ArrayList<List<K>>();
            for (var each : partial) for (K choice : choices) {
                var longer = new ArrayList<>(each);
                longer.add(choice);
                next.add(longer);
            }
            partial = next;
            if (partial.size() > MAX_VARIANTS) {
                result.clear();
                return false;
            }
        }
        for (var inside : partial) if (Collections.frequency(inside, null) < inside.size()) result.add(new Variant<>(recipe, inside));
        return true;
    }

    // Outside materials do not matter here. Whether there are enough of them is for the planner to find out.
    private List<Integer> solve(List<Variant<K>> variants, Set<K> members, K goal, CycleBudget budget) throws InterruptedException {
        var problem = CycleProblem.<K, Integer>builder();
        members.forEach(problem::member);
        for (int i = 0; i < variants.size(); i++) {
            var variant = variants.get(i);
            var spec = problem.recipe(i, i);
            for (int k = 0; k < variant.inside().size(); k++) {
                if (variant.inside().get(k) != null) spec.input(variant.inside().get(k), variant.recipe().inputs().get(k).amount());
            }
            spec.output(variant.recipe().output(), variant.recipe().yield());
            spec.add();
        }
        // Everything has to be back afterwards, plus some of the goal. Then the same can be done again.
        for (K member : members) {
            long held = Math.min(MAX_SEED, stock.getOrDefault(member, 0L));
            problem.stock(member, held);
            long needed = member.equals(goal) ? held + 1 : held;
            if (needed > 0) problem.required(member, needed);
        }
        problem.growthSelfLoop(members.size() == 1 && variants.size() == 1);
        try {
            var plan = problem.build().solve(LIMITS, budget);
            return plan.status() == CycleStatus.SUCCESS && plan.witness().size() <= MAX_LAP ? plan.witness() : null;
        } catch (CycleBudgetExhaustedException exhausted) {
            return null;
        }
    }

    /** Checks the order of crafts by running it, and sums it up as one recipe. Null if it is not repeatable. */
    private Lap<K> lap(List<Variant<K>> variants, List<Integer> order, K goal) {
        if (order.isEmpty()) return null;
        var balance = new HashMap<K, Long>();
        var seed = new LinkedHashMap<K, Long>();
        var times = new LinkedHashMap<Integer, Integer>();
        var runs = new ArrayList<Run>();
        for (int pick : order) {
            var variant = variants.get(pick);
            for (int k = 0; k < variant.inside().size(); k++) {
                K used = variant.inside().get(k);
                if (used == null) continue;
                long left = balance.merge(used, (long) -variant.recipe().inputs().get(k).amount(), Long::sum);
                if (left < 0) seed.merge(used, -left, Math::max);
            }
            balance.merge(variant.recipe().output(), (long) variant.recipe().yield(), Long::sum);
            times.merge(pick, 1, Integer::sum);
            int part = new ArrayList<>(times.keySet()).indexOf(pick);
            Run last = runs.isEmpty() ? null : runs.get(runs.size() - 1);
            if (last != null && last.part() == part) runs.set(runs.size() - 1, new Run(part, last.count() + 1));
            else runs.add(new Run(part, 1));
        }
        for (long left : balance.values()) if (left < 0) return null;
        long gain = balance.getOrDefault(goal, 0L);
        if (gain < 1 || gain > Integer.MAX_VALUE) return null;
        for (var each : seed.entrySet()) if (stock.getOrDefault(each.getKey(), 0L) < each.getValue()) return null;

        var inputs = new ArrayList<Input<K>>();
        var parts = new ArrayList<Part<K>>();
        var inner = new HashSet<K>(balance.keySet());
        for (var each : times.entrySet()) {
            var variant = variants.get(each.getKey());
            int[] outside = new int[variant.inside().size()];
            for (int k = 0; k < outside.length; k++) {
                outside[k] = -1;
                if (variant.inside().get(k) != null) continue;
                var source = variant.recipe().inputs().get(k);
                long amount = (long) source.amount() * each.getValue();
                var options = source.options().stream().filter(option -> !inner.contains(option)).toList();
                if (amount > Integer.MAX_VALUE || options.isEmpty()) return null;
                outside[k] = inputs.size();
                var input = new Input<>(options, (int) amount, source.context());
                origins.put(input, source);
                inputs.add(input);
            }
            parts.add(new Part<>(variant.recipe(), each.getValue(), variant.inside(), outside));
        }
        var recipe = new Recipe<>(new Object(), goal, (int) gain, List.copyOf(inputs));
        return new Lap<>(recipe, List.copyOf(parts), List.copyOf(runs), Collections.unmodifiableMap(seed), order.size());
    }
}
