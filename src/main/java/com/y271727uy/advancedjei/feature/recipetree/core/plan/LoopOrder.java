package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Input;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Recipe;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner.Step;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.computatio.api.cycle.CycleBudget;
import com.y271727uy.computatio.api.cycle.CycleBudgetExhaustedException;
import com.y271727uy.computatio.api.cycle.CycleCheck;
import com.y271727uy.computatio.api.cycle.CycleLimits;
import com.y271727uy.computatio.api.cycle.CyclePlan;
import com.y271727uy.computatio.api.cycle.CycleProblem;
import com.y271727uy.computatio.api.cycle.CycleStatus;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Gives a whole order to computatio's cycle solver. That one knows everything about loops: what they need to get
 * started, whether it can be made, and that a loop may use up its own stock if a few laps are enough. It is meant for
 * small networks, so only what the order can use goes into it.
 */
public final class LoopOrder<K> {
    private static final int MAX_RECIPES = 512;
    private static final CycleLimits LIMITS = new CycleLimits(0, 0, 0, 0, 0, 64L << 20);
    private static final long MAX_NANOS = 2_000_000_000L;

    /** Any of these materials. Turning one of them into it is free, and no step of the plan. */
    private record Any<K>(List<K> options) {}

    // What is executed: a recipe, or a material that stands in for an input if the recipe is null.
    private record Move<K>(Recipe<K> recipe, K option, Any<K> any) {}

    // Entries of the answer with the circuits nested. A leaf has a move and no parts.
    private record Part<K>(Move<K> move, List<Part<K>> parts, BigInteger times, Map<Object, BigInteger> need, Map<Object, BigInteger> net) {}

    private final Recipe<K> root;
    private final PlannerAmount amount;
    private final Map<K, Long> stock;
    private final List<Move<K>> moves = new ArrayList<>();
    private final Object ordered = new Object();
    private boolean complete;

    /** {@code known} is every answer of the recipe book. At least {@code amount} more of the root's output has to be there. */
    public LoopOrder(Map<Input<K>, List<Recipe<K>>> known, Recipe<K> root, PlannerAmount amount, Map<K, Long> stock) {
        this.root = root;
        this.amount = amount;
        this.stock = stock;
        complete = collect(known);
    }

    /** False if the order could use more recipes than is reasonable. */
    public boolean fits() { return complete; }

    // Backwards from the order, whatever might be of use.
    private boolean collect(Map<Input<K>, List<Recipe<K>>> known) {
        Set<Recipe<K>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        var anys = new LinkedHashSet<Any<K>>();
        var queue = new ArrayDeque<>(List.of(root));
        seen.add(root);
        while (!queue.isEmpty()) {
            var recipe = queue.poll();
            moves.add(new Move<>(recipe, null, null));
            for (var input : recipe.inputs()) {
                if (input.options().size() > 1 && anys.add(new Any<>(input.options()))) {
                    for (K option : input.options()) moves.add(new Move<>(null, option, new Any<>(input.options())));
                }
                for (var producer : known.getOrDefault(input, List.of())) if (seen.add(producer)) queue.add(producer);
            }
            if (moves.size() + queue.size() > MAX_RECIPES) return false;
        }
        return true;
    }

    private static <K> Object key(Input<K> input) { return input.options().size() == 1 ? input.options().get(0) : new Any<>(input.options()); }

    private Map<Object, BigInteger> taken(Move<K> move) {
        var result = new LinkedHashMap<Object, BigInteger>();
        if (move.recipe() == null) result.put(move.option(), BigInteger.ONE);
        else for (var input : move.recipe().inputs()) result.merge(key(input), BigInteger.valueOf(input.amount()), BigInteger::add);
        return result;
    }

    private Map<Object, BigInteger> made(Move<K> move) {
        var result = new LinkedHashMap<Object, BigInteger>();
        if (move.recipe() == null) result.put(move.any(), BigInteger.ONE);
        else {
            result.put(move.recipe().output(), BigInteger.valueOf(move.recipe().yield()));
            move.recipe().sides().forEach((side, count) -> result.merge(side, BigInteger.valueOf(count), BigInteger::add));
            if (move.recipe() == root) result.put(ordered, BigInteger.ONE);
        }
        return result;
    }

    /** The steps in the order of execution, or null if there is no plan or none was found. */
    public List<Step<K>> solve(CycleCheck check) throws InterruptedException {
        if (!complete) return null;
        var problem = CycleProblem.<Object, Integer>builder();
        var keys = new LinkedHashSet<Object>();
        for (var move : moves) {
            keys.addAll(taken(move).keySet());
            keys.addAll(made(move).keySet());
        }
        keys.forEach(problem::member);
        for (Object key : keys) {
            long held = stock.getOrDefault(key, 0L);
            if (held > 0) problem.stock(key, held);
        }
        for (int i = 0; i < moves.size(); i++) {
            var spec = problem.recipe(i, i);
            taken(moves.get(i)).forEach(spec::input);
            for (var each : made(moves.get(i)).entrySet()) spec.output(each.getKey(), each.getValue().longValueExact());
            spec.add();
        }
        // This very recipe was ordered, so others must not do all the work.
        problem.required(ordered, amount.ceilDiv(PlannerAmount.of(root.yield())).toBigInteger());
        problem.required(root.output(), amount.toBigInteger().add(BigInteger.valueOf(stock.getOrDefault(root.output(), 0L))));
        CyclePlan<Object, Integer> plan;
        try {
            plan = problem.build().solve(LIMITS, CycleBudget.of(check, CycleBudget.DEFAULT_MAX_WORK, MAX_NANOS, System::nanoTime));
        } catch (CycleBudgetExhaustedException exhausted) {
            return null;
        }
        return plan.status() == CycleStatus.SUCCESS ? new Execution().run(plan) : null;
    }

    private Part<K> leaf(Move<K> move, BigInteger times) {
        var need = taken(move);
        var net = new HashMap<>(made(move));
        need.forEach((key, count) -> net.merge(key, count.negate(), BigInteger::add));
        return repeat(new Part<>(move, List.of(), BigInteger.ONE, need, net), times);
    }

    // What the first lap needs, and more if the laps lose something.
    private static <K> Part<K> repeat(Part<K> lap, BigInteger times) {
        var need = new HashMap<>(lap.need());
        var net = new HashMap<Object, BigInteger>();
        lap.net().forEach((key, change) -> {
            net.put(key, change.multiply(times));
            if (change.signum() < 0) need.merge(key, change.negate().multiply(times.subtract(BigInteger.ONE)), BigInteger::add);
        });
        return new Part<>(lap.move(), lap.parts(), lap.times().multiply(times), need, net);
    }

    private static <K> Part<K> row(List<Part<K>> parts) {
        var need = new HashMap<Object, BigInteger>();
        var net = new HashMap<Object, BigInteger>();
        for (var part : parts) {
            part.need().forEach((key, count) -> {
                var missing = count.subtract(net.getOrDefault(key, BigInteger.ZERO));
                if (missing.signum() > 0) need.merge(key, missing, BigInteger::max);
            });
            part.net().forEach((key, change) -> net.merge(key, change, BigInteger::add));
        }
        return new Part<>(null, List.copyOf(parts), BigInteger.ONE, need, net);
    }

    /** Goes through the plan with everything in hand, so a growing loop takes larger and larger turns. */
    private final class Execution {
        private final Map<Object, BigInteger> held = new HashMap<>();
        private final Map<Any<K>, Map<K, BigInteger>> mixed = new HashMap<>();
        private final List<Step<K>> steps = new ArrayList<>();

        List<Step<K>> run(CyclePlan<Object, Integer> plan) {
            var parts = new ArrayList<Part<K>>();
            var width = new ArrayList<Integer>();
            for (var run : plan.runs()) {
                parts.add(leaf(moves.get(run.recipe()), run.count()));
                width.add(1);
                if (run.repetitions().compareTo(BigInteger.ONE) <= 0) continue;
                var lap = new ArrayList<Part<K>>();
                int entries = 0;
                while (entries < run.repeatWidth()) {
                    entries += width.remove(width.size() - 1);
                    lap.add(0, parts.remove(parts.size() - 1));
                }
                if (entries != run.repeatWidth()) return null;
                parts.add(repeat(row(lap), run.repetitions()));
                width.add(entries);
            }
            stock.forEach((key, count) -> held.put(key, BigInteger.valueOf(count)));
            for (var part : parts) if (!execute(part, BigInteger.ONE)) return null;
            return List.copyOf(steps);
        }

        private boolean execute(Part<K> part, BigInteger often) {
            var left = part.times().multiply(often);
            var need = part.move() != null ? taken(part.move()) : row(part.parts()).need();
            while (left.signum() > 0) {
                var turn = left;
                for (var each : need.entrySet()) turn = turn.min(held.getOrDefault(each.getKey(), BigInteger.ZERO).divide(each.getValue()));
                if (turn.signum() <= 0) return false;
                if (part.move() != null) {
                    if (!craft(part.move(), turn)) return false;
                } else for (var inner : part.parts()) if (!execute(inner, turn)) return false;
                left = left.subtract(turn);
            }
            return true;
        }

        private boolean craft(Move<K> move, BigInteger times) {
            taken(move).forEach((key, count) -> held.merge(key, count.multiply(times).negate(), BigInteger::add));
            made(move).forEach((key, count) -> held.merge(key, count.multiply(times), BigInteger::add));
            if (move.recipe() == null) {
                mixed.computeIfAbsent(move.any(), key -> new LinkedHashMap<>()).merge(move.option(), times, BigInteger::add);
                return true;
            }
            var supplies = new ArrayList<Map<K, PlannerAmount>>();
            for (var input : move.recipe().inputs()) {
                var wanted = times.multiply(BigInteger.valueOf(input.amount()));
                supplies.add(input.options().size() == 1 ? Map.of(input.options().get(0), PlannerAmount.of(wanted)) : draw(mixed.get(new Any<>(input.options())), wanted));
            }
            steps.add(new Step<>(move.recipe(), PlannerAmount.of(times), supplies));
            return steps.size() <= BulkPlanner.MAX_FLAT;
        }

        private Map<K, PlannerAmount> draw(Map<K, BigInteger> from, BigInteger wanted) {
            var result = new LinkedHashMap<K, PlannerAmount>();
            for (var each : List.copyOf(from.entrySet())) {
                var used = each.getValue().min(wanted);
                if (used.signum() == 0) continue;
                result.put(each.getKey(), PlannerAmount.of(used));
                from.merge(each.getKey(), used.negate(), BigInteger::add);
                wanted = wanted.subtract(used);
            }
            return result;
        }
    }
}
