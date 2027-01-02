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
import com.y271727uy.computatio.api.implicatio.Implicatio;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Finds recipes which multiply a material by feeding it back, such as copying a template. BulkPlanner never lets a
 * recipe feed itself. So one lap of such a loop becomes a single recipe that takes the outside materials and yields
 * the net gain. What the loop needs to get started has to be in stock, and is still there after every lap. Small
 * orders for which that is not enough are for {@link LoopOrder}.
 *
 * <p>The search for a loop has an allowance, and whether that lasts can depend on the order of the recipes. So the
 * order is fixed: the ordered recipe first, then the others as the recipe book was asked for them. An unlucky order
 * can take hundreds of times as long as another. So each try is short, and what remains undecided gets a longer one
 * with recipes and materials shuffled, the same way every time. Tries are measured in steps, not time, to give the
 * same result on a slow or busy computer.
 *
 * <p>This used to follow an IdentityHashMap, whose order changes from run to run. That was simple and fast, and it is
 * still right to tell inputs apart by instance. By chance it even found loops which the natural order misses, hence
 * the shuffling. But the same order of the player could find a loop at one time and none at the next. It was easy to
 * overlook: only loops at the very edge of the allowance are affected, 2 of 2120 random books, nothing fails visibly,
 * and tests with strings as materials hide that sets of materials without a hashCode of their own have no fixed order
 * either.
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
    // How many orders of recipes and materials to try, the natural one included.
    private static final int ORDERS = 3;
    // Steps for the first try at a material, doubled for each further order. Most need fewer than a thousand.
    private static final long TRY_WORK = 10_000;
    // More than this is never needed to get started.
    private static final long MAX_SEED = 64;
    // A recipe with its flexible inputs settled as far as the loop is concerned. Null means an outside material.
    private record Variant<K>(Recipe<K> recipe, List<K> inside) {}

    // A search which ran out of its allowance.
    private record Open<K>(List<Variant<K>> variants, Set<K> members, K goal) {}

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
    // The usable recipes that make or take something of a group. Large books have many groups, all of them small.
    private final Map<Set<K>, List<Recipe<K>>> near = new IdentityHashMap<>();
    private final Set<K> reachable = new HashSet<>();
    private final List<Set<K>> groups = new ArrayList<>();
    // Groups of which nothing is in stock.
    private final List<Set<K>> dormant = new ArrayList<>();
    private final List<Open<K>> undecided = new ArrayList<>();
    private long allowance = TRY_WORK;

    /** {@code known} is every answer of the recipe book so far. */
    public GrowthLoops(Map<Input<K>, List<Recipe<K>>> known, Recipe<K> root, Map<K, Long> stock) {
        this.known = known;
        this.root = root;
        this.stock = stock;
    }

    /** Quick check whether {@link #find} has anything to look at. */
    public boolean possible() {
        Set<Recipe<K>> recipes = Collections.newSetFromMap(new IdentityHashMap<>());
        var all = new ArrayList<>(List.of(root));
        for (var each : known.values()) all.addAll(each);
        var routes = Implicatio.<K, Recipe<K>>builder();
        for (var recipe : all) if (recipes.add(recipe)) {
            routes.edge(recipe, recipe.inputs().stream().map(Input::options).toList(), Stream.concat(Stream.of(recipe.output()), recipe.sides().keySet().stream()).toList());
        }
        stock.forEach((key, held) -> { if (held > 0) reachable.add(key); });
        var reach = routes.build().reach(reachable);
        reachable.addAll(reach.nodes());
        // The order in which recipes were reached depends on the hashes of the materials.
        Set<Recipe<K>> reached = Collections.newSetFromMap(new IdentityHashMap<>());
        reached.addAll(reach.edges());
        for (var recipe : all) if (reached.remove(recipe)) usable.add(recipe);
        var uses = new LinkedHashMap<K, Set<K>>();
        for (var recipe : usable) for (var input : recipe.inputs()) for (K option : input.options()) {
            if (reachable.contains(option)) uses.computeIfAbsent(option, key -> new LinkedHashSet<>()).add(recipe.output());
        }
        for (var group : Graphs.stronglyConnectedComponents(uses.keySet(), (K key) -> uses.getOrDefault(key, Set.of()))) {
            K first = group.get(0);
            if (group.size() == 1 && !uses.getOrDefault(first, Set.of()).contains(first)) continue;
            add(new LinkedHashSet<>(group));
        }
        var home = new HashMap<K, Set<K>>();
        for (var members : all()) {
            near.put(members, new ArrayList<>());
            for (K member : members) home.put(member, members);
        }
        for (var recipe : usable) {
            Set<Set<K>> touched = Collections.newSetFromMap(new IdentityHashMap<>());
            touched.add(home.get(recipe.output()));
            for (var input : recipe.inputs()) for (K option : input.options()) touched.add(home.get(option));
            for (var members : touched) if (members != null) near.get(members).add(recipe);
        }
        return !home.isEmpty();
    }

    private void add(Set<K> members) { (members.stream().anyMatch(member -> stock.getOrDefault(member, 0L) > 0) ? groups : dormant).add(members); }

    private List<Set<K>> all() { return Stream.concat(groups.stream(), dormant.stream()).toList(); }

    /** The recipe as a loop of its own if it insists on its own output and more comes back, otherwise null. */
    public static <K> Lap<K> self(Recipe<K> recipe, Map<K, Long> stock) {
        var own = List.of(recipe.output());
        var inside = new ArrayList<K>();
        for (var input : recipe.inputs()) inside.add(input.options().equals(own) ? recipe.output() : null);
        if (Collections.frequency(inside, null) == inside.size()) return null;
        return new GrowthLoops<>(Map.of(), recipe, stock).lap(List.of(new Variant<>(recipe, inside)), List.of(0), recipe.output());
    }

    /** Whether there is a loop that could multiply something if only it got started. Call {@link #possible} first. */
    public boolean gains() {
        for (var members : all()) {
            var variants = new ArrayList<Variant<K>>();
            for (var recipe : near.get(members)) if (members.contains(recipe.output()) && !settle(recipe, members, variants)) return true;
            if (!isConservingOrLossy(variants, members)) return true;
        }
        return false;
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
        for (var recipe : producers) {
            if (input.options().stream().anyMatch(option -> option.equals(recipe.output()) || recipe.sides().containsKey(option))) result.add(recipe);
        }
        for (var lap : laps) {
            // Respect recipes which the player has ruled out for this input.
            if (lap != rootLap && input.options().contains(lap.recipe().output())
                && producers.stream().anyMatch(makers.get(lap)::contains)) result.add(lap.recipe());
        }
        return result;
    }

    /** False if there is nothing to gain. Call {@link #possible} first. */
    public boolean find(CycleCheck check) throws InterruptedException {
        // Shared by all tries, so other orders come last and cannot take anything away from the first ones.
        var budget = CycleBudget.of(check, CycleBudget.DEFAULT_MAX_WORK, MAX_NANOS, System::nanoTime);
        search(check, budget);
        for (int order = 1; order < ORDERS && !undecided.isEmpty(); order++) {
            var open = List.copyOf(undecided);
            undecided.clear();
            allowance *= 2;
            for (var each : open) {
                solve(arrange(each.variants(), order), new LinkedHashSet<>(arrange(each.members(), order)), each.goal(), budget);
            }
        }
        return !laps.isEmpty();
    }

    // Shuffled, but the same way every time. Merely turning the order around hardly changes the search.
    private static <T> List<T> arrange(Collection<T> source, int order) {
        var result = new ArrayList<>(source);
        Collections.shuffle(result, new Random(order));
        return result;
    }

    private void search(CycleCheck check, CycleBudget budget) throws InterruptedException {
        int goals = 0;
        for (var members : groups) {
            check.checkpoint();
            // Recipes which multiply their own output. Everything else they need counts as an outside material.
            for (var recipe : near.get(members)) if (members.contains(recipe.output())) {
                K output = recipe.output();
                boolean hasStrictOwn = false;
                for (var input : recipe.inputs()) {
                    if (onlySelf(input, output)) {
                        hasStrictOwn = true;
                        break;
                    }
                }
                var inside = new ArrayList<K>(recipe.inputs().size());
                boolean pickedFlexible = false;
                for (var input : recipe.inputs()) {
                    boolean own;
                    if (onlySelf(input, output)) {
                        own = true;
                    } else if (!hasStrictOwn && !pickedFlexible && input.options().contains(output)) {
                        own = true;
                        pickedFlexible = true;
                    } else {
                        own = false;
                    }
                    inside.add(own ? output : null);
                }
                if (inside.contains(output)) offer(lap(List.of(new Variant<>(recipe, inside)), List.of(0), output));
            }

            var variants = new ArrayList<Variant<K>>();
            for (var recipe : near.get(members)) if (members.contains(recipe.output()) && !settle(recipe, members, variants)) break;
            if (variants.isEmpty() || variants.size() > MAX_VARIANTS || members.size() == 1 && variants.size() == 1) continue;
            if (isConservingOrLossy(variants, members)) continue;
            var wanted = new LinkedHashSet<K>();
            if (members.contains(root.output())) wanted.add(root.output());
            for (var recipe : near.get(members)) if (recipe == root || !members.contains(recipe.output())) {
                for (var input : recipe.inputs()) for (K option : input.options()) if (members.contains(option)) wanted.add(option);
            }
            for (K goal : wanted) {
                if (goal.equals(root.output()) && rootLap != null) continue;
                // The player ordered this very recipe, so others may not make the goal.
                var allowed = goal.equals(root.output()) ? variants.stream()
                    .filter(each -> each.recipe() == root || !each.recipe().output().equals(goal)).toList() : variants;
                if (allowed.isEmpty()) continue;
                if (goal.equals(root.output()) && allowed.stream().noneMatch(each -> each.recipe() == root)) continue;
                if (allowed.stream().noneMatch(each -> each.recipe().output().equals(goal))) continue;
                if (allowed != variants && isConservingOrLossy(allowed, members)) continue;
                if (++goals > MAX_GOALS) return;
                solve(allowed, members, goal, budget);
            }
        }
    }

    private record Ratio(BigInteger num, BigInteger den) {
        static final Ratio ONE = new Ratio(BigInteger.ONE, BigInteger.ONE);

        static Ratio of(BigInteger num, BigInteger den) {
            BigInteger g = num.gcd(den);
            return g.compareTo(BigInteger.ONE) > 0 ? new Ratio(num.divide(g), den.divide(g)) : new Ratio(num, den);
        }

        Ratio scale(long mul, long div) {
            return of(num.multiply(BigInteger.valueOf(mul)), den.multiply(BigInteger.valueOf(div)));
        }

        Ratio add(Ratio other) {
            BigInteger g = den.gcd(other.den);
            BigInteger left = other.den.divide(g);
            BigInteger right = den.divide(g);
            return of(num.multiply(left).add(other.num.multiply(right)), den.multiply(left));
        }

        int compareTo(Ratio other) {
            return num.multiply(other.den).compareTo(other.num.multiply(den));
        }
    }

    /**
     * Exact certificate that no non-negative combination of {@code variants} can yield a net gain
     * of any member: checks unit weights first, then tries exact rational potential weights
     * propagated along single-inside-input conversions (e.g. multi-tier packing/unpacking).
     */
    private static <K> boolean isConservingOrLossy(List<Variant<K>> variants, Set<K> members) {
        boolean allUnitNonGain = true;
        for (var variant : variants) {
            long insideSum = 0L;
            for (int k = 0; k < variant.inside().size(); k++) {
                if (variant.inside().get(k) != null) insideSum += variant.recipe().inputs().get(k).amount();
            }
            if (variant.recipe().yield() > insideSum) {
                allUnitNonGain = false;
                break;
            }
        }
        if (allUnitNonGain) return true;
        if (members.size() < 2) return false;

        // Build adjacency of single-inside-input edges (both directions) to derive candidate rational weights.
        record Edge<K>(K to, long mul, long div) {}
        Map<K, List<Edge<K>>> adj = new HashMap<>(members.size() * 2);
        for (var variant : variants) {
            K singleIn = null;
            long singleAmt = 0L;
            boolean ok = true;
            for (int k = 0; k < variant.inside().size(); k++) {
                K in = variant.inside().get(k);
                if (in == null) continue;
                if (singleIn == null) {
                    singleIn = in;
                    singleAmt = variant.recipe().inputs().get(k).amount();
                } else if (singleIn.equals(in)) {
                    singleAmt += variant.recipe().inputs().get(k).amount();
                } else {
                    ok = false;
                    break;
                }
            }
            long yield = variant.recipe().yield();
            if (!ok || singleIn == null || singleAmt <= 0L || yield <= 0L) continue;
            K out = variant.recipe().output();
            if (singleIn.equals(out)) continue;
            // Exact conservation: yield * w(out) = singleAmt * w(in) => w(out) = w(in) * singleAmt / yield
            adj.computeIfAbsent(singleIn, ignored -> new ArrayList<>(2)).add(new Edge<>(out, singleAmt, yield));
            adj.computeIfAbsent(out, ignored -> new ArrayList<>(2)).add(new Edge<>(singleIn, yield, singleAmt));
        }
        if (adj.isEmpty()) return false;

        Map<K, Ratio> weights = new HashMap<>(members.size() * 2);
        var queue = new ArrayDeque<K>();
        K seed = members.iterator().next();
        weights.put(seed, Ratio.ONE);
        queue.add(seed);
        while (!queue.isEmpty()) {
            K u = queue.poll();
            Ratio wu = weights.get(u);
            for (Edge<K> e : adj.getOrDefault(u, List.of())) {
                if (weights.containsKey(e.to())) continue;
                Ratio wv = wu.scale(e.mul(), e.div());
                if (wv.num().bitLength() > 256 || wv.den().bitLength() > 256) return false;
                weights.put(e.to(), wv);
                queue.add(e.to());
            }
        }
        if (weights.size() < members.size()) return false;

        // Verify every variant strictly satisfies yield * w(out) <= sum(inAmt * w(in)).
        for (var variant : variants) {
            Ratio outWeight = weights.get(variant.recipe().output());
            if (outWeight == null) return false;
            Ratio produced = outWeight.scale(variant.recipe().yield(), 1L);
            Ratio consumed = null;
            for (int k = 0; k < variant.inside().size(); k++) {
                K in = variant.inside().get(k);
                if (in == null) continue;
                Ratio inWeight = weights.get(in);
                if (inWeight == null) return false;
                Ratio term = inWeight.scale(variant.recipe().inputs().get(k).amount(), 1L);
                consumed = consumed == null ? term : consumed.add(term);
            }
            if (consumed == null || produced.compareTo(consumed) > 0) return false;
        }
        return true;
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
    private void solve(List<Variant<K>> variants, Set<K> members, K goal, CycleBudget budget) throws InterruptedException {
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
            var plan = problem.build().solve(LIMITS, budget.slice(allowance, MAX_NANOS));
            if (plan.status() == CycleStatus.UNKNOWN_BUDGET) undecided.add(new Open<>(variants, members, goal));
            else if (plan.status() == CycleStatus.SUCCESS && plan.witness().size() <= MAX_LAP) offer(lap(variants, plan.witness(), goal));
        } catch (CycleBudgetExhaustedException exhausted) {
            undecided.add(new Open<>(variants, members, goal));
        }
    }

    private boolean onlySelf(Input<K> input, K output) {
        if (!input.options().contains(output)) return false;
        for (K option : input.options()) {
            if (!option.equals(output) && reachable.contains(option)) return false;
        }
        return true;
    }

    /** Checks the order of crafts by running it, and sums it up as one recipe. Null if it is not repeatable. */
    private Lap<K> lap(List<Variant<K>> variants, List<Integer> order, K goal) {
        if (order.isEmpty()) return null;
        var balance = new HashMap<K, Long>();
        var seed = new LinkedHashMap<K, Long>();
        var times = new LinkedHashMap<Integer, Integer>();
        var partIndexes = new HashMap<Integer, Integer>();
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
            int part = partIndexes.computeIfAbsent(pick, ignored -> partIndexes.size());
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
