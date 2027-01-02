package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.computatio.api.dispensatio.Dispensatio;
import com.y271727uy.computatio.api.dispensatio.Limits;
import com.y271727uy.computatio.api.dispensatio.Plan;
import com.y271727uy.computatio.api.dispensatio.Solver;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2ObjectLinkedOpenHashMap;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.IntStream;

/**
 * Plans a whole order against one ledger. Demands are quantities, not single items, so the cost follows
 * the number of distinct recipes and splits rather than the amount ordered. All quantities are exact, because
 * intermediate products can exceed a long even if the order and the stock are far smaller.
 *
 * <p>This class knows nothing about Minecraft. The search can stop at a deadline and resume later. After
 * {@link #prepare} it no longer needs the recipe book, so another thread may finish the work.
 */
public final class BulkPlanner<K> {
    /** {@code options} are interchangeable. {@code context} belongs to the caller. */
    public record Input<K>(List<K> options, int amount, Object context) {}

    // ports[i] is the input of the small recipe that the large one's i-th input is a multiple of.
    private record Multiple<R>(R recipe, long factor, int[] ports) {}

    /**
     * Recipes with an equal {@code id} never nest inside each other. {@code sides} are what else every execution makes,
     * including whatever is handed back. They must not contain {@code output}.
     */
    public record Recipe<K>(Object id, K output, long yield, List<Input<K>> inputs, Map<K, Long> sides) {
        public Recipe {
            if (sides.containsKey(output)) throw new IllegalArgumentException("The output is no side product");
            sides = sides.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(sides));
        }

        public Recipe(Object id, K output, long yield, List<Input<K>> inputs) { this(id, output, yield, inputs, Map.of()); }

        // Recipes are looked up all the time, and the id alone tells them apart well enough.
        @Override
        public int hashCode() { return id.hashCode(); }
    }

    /** Producers in order of preference. Those which make it on the side may be left out: then they are not run for that
         * alone, but what they leave is used. Repeated calls should return the same recipe instances. */
    public interface Book<K> {
        List<Recipe<K>> producing(Input<K> input);

        /** Whether the player picked this recipe. Then a plan does not do without it only to save something. */
        default boolean picked(Recipe<K> recipe) { return false; }

        /** How much an execution counts when plans are compared, at least 0. */
        default long weight(Recipe<K> recipe) { return 1; }
    }

    /** Steps are in a valid execution order. {@code supplies} holds the materials used for each input. */
    public record Step<K>(Recipe<K> recipe, PlannerAmount times, List<Map<K, PlannerAmount>> supplies) {}

    /** These steps in order, {@code times} times in a row. */
    public record Round<K>(List<Step<K>> steps, PlannerAmount times) {}

    /** MISSING means that no route has enough. LIMIT means the search gave up without an answer. */
    public enum Status { RUNNING, SUCCESS, MISSING, LIMIT }

    // Work allowed for each level of detail when an amount has to be split between sources.
    private static final int[] MAX_WORK = {5_000, 30_000, 50_000, 70_000};
    private static final int SMALL_AMOUNT = 8;
    // Room for an order of 1024 digits and another 300 for what goes into one item.
    private static final int MAX_BITS = 4400;
    // Shares are weighed as doubles, which end at 1023.
    private static final int MAX_WEIGHED_BITS = 700;
    private static final int MAX_DIRECT = 16_384;
    public static final int DEFAULT_MAX_RECIPES = 4096;
    // Steps of the direct pass before looking up the remaining recipes, so that a worker can take over.
    private static final int PREPARED_STEPS = 2_000;
    private static final int MAX_SEEN = 100_000;
    private static final int MAX_DEPTH = 24;
    private static final int MAX_DIRECT_TRIES = 32;
    private static final int MAX_BANS = 64;
    private static final int MAX_CANCELS = 64;
    private static final int MAX_RETRIES = 40;
    private static final long MAX_ASTRAY = 500_000L;
    private static final int MAX_CORRECTIONS = 12;
    // About 20 seconds of weighing routes, which only networks of many thousand patterns get near.
    private static final long MAX_EFFORT = 400_000_000L;
    private static final long MAX_SPLIT_EFFORT = 60_000_000L;
    // After this much, large networks try the smallest batches before they go on.
    private static final long MAX_FIRST_EFFORT = 10_000_000L;
    private static final int MAX_ROUNDINGS = 24;
    private static final int MIN_IMPROVABLE = 2;
    // Larger networks get a quote first. Improvements then only look at what is near to the plan.
    private static final int MIN_QUOTED = 2_000;
    // The same if there are free loops, as only what uses them is left to decide.
    private static final int MIN_POOLED = 256;
    // Pooling prices everything there is. In a large network that takes longer than all the rest, and leads astray.
    private static final int MAX_POOLED = MIN_QUOTED;
    private static final int MAX_NEARBY = 3_000;
    private static final int MAX_REGION = 16_000;
    // Up to here all of it is priced. A region is faster, but may leave out what would have been cheaper.
    private static final int MAX_PRICED = 120_000;
    private static final int MAX_CHOICES = 6;
    private static final long MAX_THRIFT = 1_000_000L;
    private static final long MAX_MENDING = 5_000_000L;
    // Looking for a proof that materials are missing takes a few milliseconds, or long if numbers have many digits.
    private static final Limits PROOF_LIMITS = new Limits(20_000_000L, 0);
    private static final int MAX_PROOF_BITS = 128;
    // Longer plans are loops which run many times. GrowthLoops handles those.
    private static final int MAX_SPARE_STEPS = 256;
    private static final int MAX_PERIOD = 4;
    public static final int MAX_FLAT = 2048;
    private static final int MAX_ROUND_STEPS = 100_000;
    private static final long FIRST_PROOF_EFFORT = 20_000L;
    private static final Object PERMIT = new Object();
    private static final double MAX_LINKED = 1L << 40;
    // How much of an order to leave to an exact search when the shares do not round well.
    private static final int[] REMAINDERS = {8, 16, 32, 64, 128, 256, 16, 64, 256};

    private final class Port {
        final Input<K> source;
        final int[] options;
        List<Node> producers;
        // The producers as the direct pass prefers them. It always judges by the initial stock.
        List<Node> preferred;
        // Producer picked by the direct pass numbered chosenBy.
        Node chosen;
        int chosenBy;
        // A plan that may use this material here, as the last one that was checked.
        Object allowedFor;
        int allowed;

        Port(Input<K> source) {
            this.source = source;
            options = source.options().size() == 1 ? new int[]{idOf(source.options().get(0))}
                : source.options().stream().distinct().mapToInt(BulkPlanner.this::idOf).toArray();
        }

        boolean accepts(int material) {
            for (int option : options) if (option == material) return true;
            return false;
        }

        List<Node> producers() {
            if (producers == null) {
                producers = new ArrayList<>();
                if (detached) {
                    // Too far away to have been looked up in time.
                    incomplete = true;
                    return producers;
                }
                for (Recipe<K> recipe : lookup(source)) {
                    Node node = nodeOf(recipe);
                    if (!producers.contains(node)) producers.add(node);
                }
            }
            return producers;
        }
    }

    private static final int[] ONLY = {0};

    private final class Node {
        final Recipe<K> source;
        final int output;
        // Everything it makes, the output first.
        final int[] outputs;
        final long[] yields;
        final long code = mix(nodes.size() + 1);
        final List<Port> ports;
        // Inputs with fewer alternatives last, as the tasks for them are stacked.
        final int[] slots;
        // Whether the initial stock rules this recipe out, once the direct pass has asked.
        Boolean hopeless;
        boolean alive = true;
        // Where it is among those that were scanned.
        int index;
        // Whether it only turns one member of a free loop into another.
        boolean turns;
        boolean expanded;
        boolean rejected;
        // Valid for the direct pass numbered seenBy.
        int seenBy;
        boolean open;
        // In executions.
        PlannerAmount demand = PlannerAmount.ZERO;
        // Recipes which are exactly this one several times over, the largest first. Calculations leave them out.
        List<Multiple<Node>> multiples = List.of();
        Batches batches;
        boolean multiple;
        // The same, but what goes round in a free loop is needed only once however large the recipe is.
        List<Multiple<Node>> loopMultiples = List.of();
        boolean loopMultiple;
        // What is demanded of each output, if there are several.
        final PlannerAmount[] demands;

        Node(Recipe<K> source) {
            this.source = source;
            output = idOf(source.output());
            outputs = new int[1 + source.sides().size()];
            yields = new long[outputs.length];
            outputs[0] = output;
            yields[0] = source.yield();
            int next = 1;
            for (var side : source.sides().entrySet()) {
                outputs[next] = idOf(side.getKey());
                yields[next++] = side.getValue();
            }
            demands = new PlannerAmount[outputs.length];
            sided |= outputs.length > 1;
            ports = new ArrayList<>(source.inputs().size());
            for (Input<K> input : source.inputs()) ports.add(new Port(input));
            slots = ports.size() == 1 ? ONLY : IntStream.range(0, ports.size()).boxed()
                .sorted(Comparator.comparingInt(slot -> -ports.get(slot).options.length)).mapToInt(Integer::intValue).toArray();
        }

        /** Which of the outputs this input takes. */
        int serves(Port port) {
            if (outputs.length > 1) for (int i = 0; i < outputs.length; i++) {
                for (int option : port.options) if (option == outputs[i]) return i;
            }
            return 0;
        }

        long yield(Port port) { return yields[serves(port)]; }

        long makes(int material) {
            for (int i = 0; i < outputs.length; i++) if (outputs[i] == material) return yields[i];
            return 0;
        }
    }

    /** One batch of a recipe. The parent chain is what prevents a recipe from feeding itself. */
    private final class Fire {
        final Node node;
        final PlannerAmount times;
        final Fire parent;
        // The output it was started for. The others are free for anyone once it is done.
        final int serves;
        final int depth;
        final long hash;

        Fire(Node node, PlannerAmount times, Fire parent, int serves) {
            this.node = node;
            this.serves = serves;
            this.times = times;
            this.parent = parent;
            depth = parent == null ? 0 : parent.depth + 1;
            hash = mix((parent == null ? 0 : parent.hash) + node.code + serves + (node.outputs.length > 1 ? print(times) : 0));
        }

        boolean uses(Object id) {
            for (Fire fire = this; fire != null; fire = fire.parent) {
                if (fire.node.source.id().equals(id)) return true;
            }
            return false;
        }
    }

    /**
     * Remaining work as an immutable list. A null {@code port} finishes {@code owner} and releases its
     * {@code need} surplus items. Only then may others use them, which keeps completion order executable.
     */
    private final class Task {
        final Fire owner;
        final int slot;
        final Port port;
        final PlannerAmount need;
        final int source;
        final List<Node> order;
        final Task next;
        private boolean hasOrderHash;
        private long orderHash;
        private boolean hashed;
        private long hash;

        Task(Fire owner, int slot, Port port, PlannerAmount need, int source, List<Node> order, Task next) {
            this(owner, slot, port, need, source, order, next, false, 0L);
        }

        private Task(Fire owner, int slot, Port port, PlannerAmount need, int source, List<Node> order, Task next,
                     boolean hasOrderHash, long orderHash) {
            this.owner = owner;
            this.slot = slot;
            this.port = port;
            this.need = need;
            this.source = source;
            this.order = order;
            this.next = next;
            this.hasOrderHash = hasOrderHash;
            this.orderHash = orderHash;
        }

        long hash() {
            if (!hashed) {
                long h = mix((next == null ? 1 : next.hash()) + owner.hash);
                h = mix(h + print(need) * 31 + slot);
                h = mix(h + source);
                if (order != null) {
                    h = mix(h + orderHash());
                }
                hash = h;
                hashed = true;
            }
            return hash;
        }

        private long orderHash() {
            if (!hasOrderHash) {
                long h = 1L;
                for (Node node : order) h = mix(h + node.code);
                orderHash = h;
                hasOrderHash = true;
            }
            return orderHash;
        }

        Task with(PlannerAmount left, int nextSource, List<Node> nextOrder) {
            boolean reuseOrderHash = nextOrder == order && hasOrderHash;
            return new Task(owner, slot, port, left, nextSource, nextOrder, next, reuseOrderHash, orderHash);
        }
    }

    private final class Use {
        final Fire owner;
        final int slot;
        final int material;
        final PlannerAmount amount;
        final Use next;

        Use(Fire owner, int slot, int material, PlannerAmount amount, Use next) {
            this.owner = owner;
            this.slot = slot;
            this.material = material;
            this.amount = amount;
            this.next = next;
        }
    }

    private final class Done {
        final Fire fire;
        final Done next;

        Done(Fire fire, Done next) {
            this.fire = fire;
            this.next = next;
        }
    }

    private final class State {
        final Task tasks;
        final PlannerAmount[] stock;
        final long stockHash;
        final Use uses;
        final Done done;

        State(Task tasks, PlannerAmount[] stock, long stockHash, Use uses, Done done) {
            this.tasks = tasks;
            this.stock = stock;
            this.stockHash = stockHash;
            this.uses = uses;
            this.done = done;
        }

        State at(Task task) { return new State(task, stock, stockHash, uses, done); }
    }

    /** Retry the head demand of {@code state} with the next of {@code amounts}. */
    private final class Choice {
        final State state;
        final PlannerAmount[] amounts;
        int next = 1;

        Choice(State state, PlannerAmount[] amounts) {
            this.state = state;
            this.amounts = amounts;
        }
    }

    /** A recipe whose inputs are being given producers. */
    private final class Visit {
        final Node node;
        int next;

        Visit(Node node) { this.node = node; }
    }

    private final Book<K> book;
    private final int maxRecipes;
    // Every answer of the book so far, by input instance and in the order asked. See GrowthLoops about the order.
    private final Map<Input<K>, List<Recipe<K>>> known = new Reference2ObjectLinkedOpenHashMap<>();
    private boolean detached;
    private final Map<K, Integer> ids = new HashMap<>();
    private final List<K> materials = new ArrayList<>();
    private final Map<Recipe<K>, Node> nodes = new IdentityHashMap<>();
    // Ledger position by material id, or -1 while no stock of it ever existed.
    private int[] places = new int[64];
    private int placed;
    private final PlannerAmount[] initialStock;
    private final Deque<Choice> choices = new ArrayDeque<>();
    // Two-generation fingerprints of explored work and ledger so reaching the cap never drops all history at once.
    private LongOpenHashSet seen = new LongOpenHashSet();
    private LongOpenHashSet previousSeen = new LongOpenHashSet();
    // Materials with no alive producer anywhere in the fully-scanned recipe graph (pure raw materials).
    private boolean[] rawMaterial;
    private final Deque<Node> toScan = new ArrayDeque<>();
    private final List<Node> scanned = new ArrayList<>();
    private final Node root;
    private final PlannerAmount rootTimes;
    private int pass;
    private int visited;
    private final Deque<Visit> visits = new ArrayDeque<>();
    private final List<Node> order = new ArrayList<>();
    private boolean directActive = true;
    private int tries;
    private State start;
    private int detail;
    private boolean skipped;
    private boolean pruned;
    private Mixture mixture;
    // All recipes together, set aside until the smallest batches were tried.
    private Mixture paused;
    private boolean fineTried;
    private boolean weighed;
    // What the last search for prices knew. The order is the last one.
    private List<ShortageProof.Process> market;
    private List<Node> traded;
    private int mixes;
    // What was last rounded, whether or not there is enough for it.
    private List<Step<K>> attempted;
    // Recipes that could not take turns because they wait for each other.
    private List<Node> stuck;
    // Whether recipes of the plan take turns.
    private boolean turns;
    // Whether the plan works, but may still get cheaper.
    private boolean draft;
    private boolean makeshift;
    private Thrift thrift;
    private Mixture thriftMix;
    // Whether free loops were taken as one material to make the plan cheaper, and whether that is going on.
    private boolean pooled;
    private boolean pooling;
    // Whether that was tried without any plan to begin with, and what it began with if that worked.
    private boolean offered;
    private long[] offer;
    private boolean quoted;
    // The plan before it was improved.
    private List<Step<K>> firstSteps;
    private List<Round<K>> firstRounds;
    private long effortLeft = MAX_EFFORT;
    private long splitEffort = MAX_SPLIT_EFFORT;
    private boolean mixing;
    private Split split;
    private Solver<Object, Node> proof;
    private boolean proofTried;
    // A plan which turned up instead of a proof. It ignores which recipes are preferred, so it only serves in need.
    private List<Round<K>> spare;
    private List<Round<K>> rounds;
    private boolean fineProof;
    private boolean fineProofTried;
    private Solver<Object, Node> pausedProof;
    // Null if there are none, or if they did not work out.
    private FreeLoops<Node> loops;
    // The only recipe of a material that is made one at a time from a single other one and never in stock. Such chains are
    // replaced by what they begin with.
    private final Map<Integer, Node> links = new HashMap<>();
    // Set for the planner which handles such a remainder.
    private boolean partial;
    private boolean incomplete;
    // Whether anything makes more than one thing. Then only a proof can tell that materials are missing, as the search
    // does not try every order in which something could be left over for others.
    private boolean sided;
    private int work;
    private int ticks;
    private State state;
    private Status status = Status.RUNNING;
    private List<Step<K>> steps = List.of();

    public BulkPlanner(Book<K> book, Map<K, Long> stock, Recipe<K> root, long times) {
        this(book, stock, root, times, DEFAULT_MAX_RECIPES);
    }

    public BulkPlanner(Book<K> book, Map<K, Long> stock, Recipe<K> root, PlannerAmount times) {
        this(book, exact(stock), DEFAULT_MAX_RECIPES, root, times);
    }

    /** {@code maxRecipes} limits how many recipes are looked up. Networks with more patterns need a higher one. */
    public BulkPlanner(Book<K> book, Map<K, Long> stock, Recipe<K> root, long times, int maxRecipes) {
        this(book, exact(stock), maxRecipes, root, PlannerAmount.of(times));
    }

    private BulkPlanner(Book<K> book, Map<K, PlannerAmount> stock, int maxRecipes, Recipe<K> root, PlannerAmount times) {
        this.maxRecipes = maxRecipes;
        if (times.signum() < 1) throw new IllegalArgumentException("times must be positive");
        this.book = book;
        initialStock = new PlannerAmount[stock.size()];
        stock.forEach((key, amount) -> initialStock[place(idOf(key))] = amount);
        this.root = nodeOf(root);
        rootTimes = times;
        this.root.alive = false;
        toScan.add(this.root);
        scanned.add(this.root);
    }

    private static <K> Map<K, PlannerAmount> exact(Map<K, Long> stock) {
        var result = new LinkedHashMap<K, PlannerAmount>();
        stock.forEach((key, amount) -> result.put(key, PlannerAmount.of(amount)));
        return result;
    }

    public Status status() { return status; }

    /**
     * Whether the plan is one of last resort. It works, but ignores which recipes are preferred, and may pile up
     * intermediate products. A plan with loops of their own is better.
     */
    public boolean makeshift() { return status == Status.SUCCESS && (rounds != null || turns || makeshift); }

    /**
     * Execution order, producers first. The ordered recipe comes last, unless it has side products: then it may run in
     * several steps, as the others may need those. Empty unless successful.
     *
     * @throws IllegalStateException if {@link #length} is beyond {@link #MAX_FLAT}
     */
    public List<Step<K>> steps() {
        if (status != Status.SUCCESS) return List.of();
        if (rounds == null || !steps.isEmpty()) return steps;
        if (length() > MAX_FLAT) throw new IllegalStateException("Too many steps, use rounds");
        var result = new ArrayList<Step<K>>();
        for (var round : rounds) for (int i = round.times().intValue(); i > 0; i--) result.addAll(round.steps());
        return steps = List.copyOf(result);
    }

    /** How many steps there are if every round is written out. */
    public long length() {
        if (rounds == null) return steps.size();
        var total = PlannerAmount.ZERO;
        for (var round : rounds) total = total.add(round.times().multiply(round.steps().size()));
        return total.longValueSaturated();
    }

    /** The same as {@link #steps}, but something that has to come back before it is used again does not add up. */
    public List<Round<K>> rounds() {
        return rounds != null ? rounds : steps.isEmpty() ? List.of() : List.of(new Round<>(steps, PlannerAmount.ONE));
    }

    /** Continue until an answer or {@code System.nanoTime()} reaches {@code deadline}. */
    public Status advance(long deadline) { return advance(deadline, false); }

    /** Every answer of the recipe book so far, by input instance and in the order asked. */
    public Map<Input<K>, List<Recipe<K>>> known() { return Collections.unmodifiableMap(known); }

    /**
     * Like {@link #advance}, but leaves the long calculations for later. True with an answer or once the recipe
     * book is no longer needed. The planner may then move to another thread, as long as only one uses it at a time.
     */
    public boolean prepare(long deadline) {
        advance(deadline, true);
        return detached || status != Status.RUNNING;
    }

    private Status advance(long deadline, boolean prepareOnly) {
        try {
            return run(deadline, prepareOnly);
        } catch (ArithmeticException overflow) {
            if (draft) return status = Status.SUCCESS;
            // See MAX_BITS.
            steps = List.of();
            return status = Status.LIMIT;
        }
    }

    private Status run(long deadline, boolean prepareOnly) {
        if (start == null) {
            state = start = open(new State(null, initialStock, 0, null, null), root, rootTimes, null, 0, PlannerAmount.ZERO);
            if (!partial && directBatches()) return status = steps.isEmpty() ? Status.MISSING : Status.SUCCESS;
        }
        while (status == Status.RUNNING && !(prepareOnly && mixing)) {
            if (draft || pooling) {
                improve();
                if (System.nanoTime() - deadline >= 0 || prepareOnly && detached) break;
                continue;
            }
            if (directActive && (detached || !prepareOnly || ticks < PREPARED_STEPS)) direct();
            else if (!pruned) scan();
            // The search finds better plans in a small network.
            else if (loops != null && !offered && !partial && scanned.size() >= MIN_POOLED && scanned.size() < MAX_POOLED) {
                offered = true;
                pooling = pool(null);
            }
            else if (!quoted && !partial && scanned.size() >= MIN_QUOTED) {
                if (quote()) found();
            }
            // Mixtures seldom work out if things are made together, so the exact way goes first.
            else if (sided && (mixing || mixes > 0) && !partial && !proofTried) prove();
            else if (mixing) {
                mixing = false;
                if (!partial && priced(1)) status = Status.MISSING;
                else mixture = mixture(false);
            } else if (mixture != null) blend();
            else if (mixes > 0 && !partial && !weighed) {
                weighed = true;
                if (priced(ShortageProof.MAX_ROUNDS)) status = Status.MISSING;
                else if (paused != null) guess(paused);
                market = null;
            } else if (mixes > 0 && !partial && !fineTried) {
                fineTried = true;
                mixture = mixture(true);
            } else if (paused != null) {
                mixture = paused;
                paused = null;
            } else if (split != null) divide(deadline);
            else if (mixes > 0 && !partial && !proofTried) prove();
            else if (++work > (partial ? MAX_WORK[0] : MAX_WORK[detail])) refine();
            else search();
            if (directActive && (++ticks & 3) != 0 && (detached || ticks < PREPARED_STEPS)) continue;
            if ((work & 15) == 0 && System.nanoTime() - deadline >= 0) break;
        }
        return status;
    }

    /** There is a plan that works. Whatever follows only makes it cheaper. */
    private void found() {
        directActive = false;
        // Parts of an order are improved together with the rest.
        if (partial || !improvable()) {
            if (rounds == null) steps = fold(steps);
            status = Status.SUCCESS;
        } else {
            makeshift = rounds != null || turns;
            firstSteps = steps;
            firstRounds = rounds;
            draft = true;
        }
    }

    /**
     * Goes back to the plan as it was before it was improved. That one may still work out if the caller knows more about
     * the recipes than it told, such as what has to be there to start a loop. False if there is no other plan.
     */
    public boolean revert() {
        if (status == Status.SUCCESS && offer != null) {
            var plan = unrolled(thriftMix, offer);
            offer = null;
            if (plan == null) return false;
            steps = List.of();
            rounds = plan;
            return true;
        }
        if (status != Status.SUCCESS || firstSteps == null) return false;
        steps = firstRounds == null ? fold(firstSteps) : firstSteps;
        rounds = firstRounds;
        firstSteps = null;
        return true;
    }

    /** Small orders are not worth the time, and the player's own choice is not up for discussion. */
    private boolean improvable() {
        if (rootTimes.bitLength() >= 40) return false;
        var total = PlannerAmount.ZERO;
        boolean free = false;
        if (rounds == null) for (var step : steps) {
            total = total.add(step.times());
            free |= step.recipe() != root.source && !book.picked(step.recipe());
        }
        else for (var round : rounds) for (var step : round.steps()) {
            total = total.add(step.times().multiply(round.times()));
            free |= step.recipe() != root.source && !book.picked(step.recipe());
        }
        return free && total.compareTo(PlannerAmount.of(MIN_IMPROVABLE)) > 0;
    }

    private void improve() {
        if (!pruned) {
            scan();
            if (status == Status.RUNNING) return;
        } else if (!pooled && !pooling) {
            pooled = true;
            if (loops != null && scanned.size() < MAX_POOLED) {
                var mix = mixture(false, null);
                pooling = mix != null && pool(mix);
            }
            return;
        } else if (pooling) {
            for (int i = 0; i < 16; i++) if (thrift.effort() > MAX_THRIFT || !thrift.step()) {
                pooling = false;
                if (unpool()) status = Status.SUCCESS;
                if (draft || status != Status.SUCCESS) {
                    offer = null;
                    thriftMix = null;
                }
                thrift = null;
                break;
            }
            return;
        } else if (!quoted && scanned.size() >= MIN_QUOTED) {
            quote();
            return;
        } else if (thrift == null) {
            if (thriftMix == null) thriftMix = scanned.stream().anyMatch(node -> node.alive && !node.expanded) ? null : mixture(false);
            long[] runs = thriftMix == null ? null : runs(thriftMix);
            if (runs != null) {
                var fixed = new BitSet();
                for (Node node : thriftMix.recipes) if (node == root || book.picked(node.source)) fixed.set(thriftMix.columns.get(node));
                var weight = weights(thriftMix);
                double[] every = new double[runs.length];
                Arrays.fill(every, 1);
                var mix = thriftMix;
                // Only what can go round in circles has to be tried.
                var batches = mix.recipes.stream().map(node -> node.multiples.isEmpty() ? null : batches(node)).toArray(Batches[]::new);
                thrift = new Thrift(mix.balances, weight, batches, limits(mix), runs, fixed, sorted(mix, every) != null ? null : this::orderly, false, 0);
                return;
            }
        } else {
            for (int i = 0; i < 16; i++) if (thrift.effort() > MAX_THRIFT || !thrift.step()) {
                if (!thrift.unchanged() && orderly(thrift.runs())) {
                    boolean before = turns;
                    adopt(scheduled(thriftMix, thrift.runs()));
                    turns = before;
                }
                thrift = null;
                break;
            }
            if (thrift != null) return;
        }
        if (rounds == null) steps = fold(steps);
        status = Status.SUCCESS;
    }

    /**
     * Starts to make the plan cheaper with each free loop as a single material. To use it takes what it takes to turn
     * it back. So a change is a matter of a few recipes instead of all the turns that come with it, and what ends up in
     * another state is not used up. Without a plan, a {@link Quote} for the few recipes that remain is the beginning.
     * False if it does not work that way.
     */
    private boolean pool(Mixture known) {
        if (rootTimes.bitLength() >= 40 || scanned.stream().anyMatch(node -> node.alive && !node.expanded)) return false;
        long[] runs = known == null ? null : runs(known);
        if (known != null && runs == null) return false;
        Mixture mix = known;
        if (known == null) {
            var near = new HashSet<Node>();
            for (Node node : scanned) if (!node.turns) near.add(node);
            else if (node.alive && book.picked(node.source)) return false;
            mix = mixture(false, near);
            if (mix == null) return false;
        }
        long[] weight = weights(mix), limit = limits(mix);
        int[] same = IntStream.range(0, limit.length).toArray();
        var first = new HashMap<Integer, Integer>();
        mix.rows.forEach((material, row) -> {
            if (!loops.contains(material)) return;
            Integer other = first.putIfAbsent(loops.of(material), row);
            limit[row] = 0;
            if (other != null) same[row] = other;
        });
        // Also what is in a state that no recipe here asks for.
        for (int id = 0; id < materials.size(); id++) addStock(id, first, limit);
        var fixed = new BitSet();
        var lent = new HashSet<Integer>();
        double[] every = new double[mix.balances.size()];
        Arrays.fill(every, 1);
        for (Node node : mix.recipes) {
            int column = mix.columns.get(node);
            boolean picked = book.picked(node.source);
            if (node == root || picked) fixed.set(column);
            if (node.turns) {
                if (picked) return false;
                fixed.set(column);
                if (runs != null) runs[column] = 0;
                every[column] = 0;
                continue;
            }
            for (Port port : node.ports) {
                if (port.options.length > 1) {
                    for (int option : port.options) if (loops.contains(option)) return false;
                    continue;
                }
                if (loops.contains(port.options[0])) for (int i = 0; i < node.outputs.length; i++) {
                    if (loops.of(node.outputs[i]) != loops.of(port.options[0])) continue;
                    var path = loops.path(node.outputs[i], port.options[0]);
                    if (path == null) return false;
                    long turn = 0;
                    for (var each : path) turn += book.weight(each.recipe().source);
                    weight[column] += turn * Math.min(node.yields[i], port.source.amount());
                }
            }
        }
        var columns = new ArrayList<RouteMix.Column>();
        for (int c = 0; c < every.length; c++) columns.add(pooled(mix, c, same, first));
        if (runs == null) {
            runs = new Quote(columns, weight, limit, rootTimes.longValue(), true).plan();
            if (runs == null) runs = new Quote(columns, weight, limit, rootTimes.longValue(), false).plan();
            if (runs == null) return false;
            offer = runs.clone();
        }
        if (sorted(mix, Arrays.stream(runs).asDoubleStream().toArray()) == null) return false;
        for (Node node : mix.recipes) if (runs[mix.columns.get(node)] > 0) {
            for (Port port : node.ports) if (port.options.length == 1 && loops.contains(port.options[0])) {
                if (Arrays.stream(node.outputs).anyMatch(output -> loops.of(output) == loops.of(port.options[0]))) lent.add(loops.of(port.options[0]));
            }
        }
        Mixture chosen = mix;
        Predicate<long[]> runnable = sorted(mix, every) != null ? null
            : times -> sorted(chosen, Arrays.stream(times).asDoubleStream().toArray()) != null;
        thrift = new Thrift(columns, weight, new Batches[weight.length], limit, runs, fixed, runnable, true, lent.size());
        thriftMix = mix;
        return true;
    }

    private void addStock(int id, Map<Integer, Integer> first, long[] limit) {
        Integer row = loops.contains(id) ? first.get(loops.of(id)) : null;
        if (row != null) limit[row] = Math.min(1L << 60, limit[row] + Math.min(1L << 60, capped(stocked(initialStock, id))));
    }

    /** The column with each free loop as a single row. */
    private RouteMix.Column pooled(Mixture mix, int c, int[] same, Map<Integer, Integer> first) {
        var column = mix.balances.get(c);
        Node node = c < mix.recipes.size() ? mix.recipes.get(c) : null;
        int[] at = new int[column.rows().length + (node == null ? 0 : node.outputs.length)];
        double[] amounts = new double[at.length];
        int terms = 0;
        if (node == null || !node.turns) for (int i = 0; i < column.rows().length; i++) {
            terms = addColumnTerm(at, amounts, terms, same[column.rows()[i]], column.amounts()[i]);
        }
        // States that only the turns take have no row yet.
        if (node != null && node != root && !node.turns) for (int i = 0; i < node.outputs.length; i++) {
            Integer row = mix.rows.containsKey(node.outputs[i]) ? null : first.get(loops.of(node.outputs[i]));
            if (row != null) terms = addColumnTerm(at, amounts, terms, row, -node.yields[i]);
        }
        return compact(at, amounts, terms);
    }

    /** Puts the turns back into the plan, and keeps it unless it is longer than before. False if there is no way. */
    private boolean unpool() {
        var plan = unrolled(thriftMix, thrift.runs());
        if (plan == null) return false;
        if (!draft) {
            steps = List.of();
            rounds = plan;
            return true;
        }
        double now = weight(plan), before = weight(rounds == null ? List.of(new Round<>(steps, PlannerAmount.ONE)) : rounds);
        if (now < before || now == before && !thrift.unchanged()) {
            steps = List.of();
            rounds = plan;
        }
        return true;
    }

    private double weight(List<Round<K>> plan) {
        double result = 0;
        for (var round : plan) for (var step : round.steps()) if (step.recipe() != root.source) {
            result += (double) book.weight(step.recipe()) * step.times().doubleValue() * round.times().doubleValue();
        }
        return result;
    }

    /** One recipe after the other, as often at once as there is enough of the free loops it uses. Null if there is none. */
    private List<Round<K>> unrolled(Mixture mix, long[] runs) {
        try {
            return new Unrolling(mix, runs).rounds();
        } catch (ArithmeticException overflow) {
            return null;
        }
    }

    /** Puts a plan for which each free loop was a single material in order, and the turns back into it. */
    private final class Unrolling {
        private static final long MUCH = 1L << 60;

        final Mixture mix;
        final long[] runs;
        final long[] left;
        // By material. Nothing may ever be short, which is checked with every step.
        final long[] stock = new long[materials.size()];
        // What there was before the lap of everything that it changes, and the least there was in between.
        final long[] before = new long[stock.length];
        final long[] least = new long[stock.length];
        final int[] changed = new int[stock.length];
        final BitSet isChanged = new BitSet();
        int changes;
        // What runs for each material, as the player may have ruled out some recipes for an input.
        final Map<Integer, List<Node>> makers = new HashMap<>();
        final List<Round<K>> result = new ArrayList<>();
        List<Step<K>> steps;
        boolean fold;

        Unrolling(Mixture mix, long[] runs) {
            this.mix = mix;
            this.runs = runs;
            left = runs.clone();
            for (int id = 0; id < stock.length; id++) stock[id] = Math.min(MUCH, capped(stocked(initialStock, id)));
        }

        List<Round<K>> rounds() {
            if (runs[mix.columns.get(root)] != rootTimes.longValue()) return null;
            var sorted = sorted(mix, Arrays.stream(runs).asDoubleStream().toArray());
            if (sorted == null) return null;
            for (Node node : sorted) makers.computeIfAbsent(node.output, key -> new ArrayList<>(2)).add(node);
            for (Node node : sorted) if (!run(node)) return null;
            long length = 0;
            for (var round : result) length += Math.multiplyExact(round.times().longValue(), (long) round.steps().size());
            if (length > MAX_SPARE_STEPS) return List.copyOf(result);
            // Short plans are written out, as not everyone can deal with rounds.
            var flat = new ArrayList<Round<K>>();
            for (var round : result) for (long lap = round.times().longValue(); lap > 0; lap--) flat.add(new Round<>(round.steps(), PlannerAmount.ONE));
            return List.copyOf(flat);
        }

        private boolean run(Node node) {
            boolean first = true;
            for (long times = runs[mix.columns.get(node)]; times > 0; first = false) {
                long most = times;
                for (Port port : node.ports) if (loops.contains(port.options[0])) {
                    long there = 0, need = 0;
                    for (int member : loops.members(port.options[0])) there = Math.addExact(there, stock[member]);
                    for (Port other : node.ports) if (loops.of(other.options[0]) == loops.of(port.options[0])) need += other.source.amount();
                    most = Math.min(most, there / need);
                }
                if (most == 0 || result.size() == MAX_FLAT) return false;
                for (int i = 0; i < changes; i++) isChanged.clear(changed[i]);
                changes = 0;
                steps = new ArrayList<>();
                fold = false;
                long again = lap(node, most);
                if (again == 0) return false;
                // The first time takes what there is. After that, each lap begins where the last one ended.
                again = first ? 1 : Math.min(again, times / most);
                for (int i = 0; i < changes && again > 1; i++) {
                    int id = changed[i];
                    if (loops.contains(id) && stock[id] != before[id]) again = 1;
                    // Every lap changes the stock by the same. So if the first one works, only the last one can fail.
                    else if (stock[id] < before[id]) again = Math.min(again, 1 + least[id] / (before[id] - stock[id]));
                }
                for (int i = 0; i < changes && again > 1; i++) {
                    stock[changed[i]] = Math.addExact(stock[changed[i]], Math.multiplyExact(stock[changed[i]] - before[changed[i]], again - 1));
                }
                for (Port port : node.ports) if (port.options.length > 1) for (int k = 0; k < port.options.length; k++) {
                    var taken = steps.get(steps.size() - 1).supplies().get(node.ports.indexOf(port)).get(materials.get(port.options[k]));
                    if (taken != null) left[mix.splits.get(port) + k] -= Math.multiplyExact(taken.longValue(), again);
                }
                times -= most * again;
                result.add(new Round<>(fold ? fold(steps) : List.copyOf(steps), PlannerAmount.of(again)));
            }
            return true;
        }

        /** Runs the recipe that often at once. Returns how often in a row its inputs allow for the same, or 0 if they do not. */
        private long lap(Node node, long times) {
            long again = Long.MAX_VALUE;
            var supplies = new ArrayList<Map<K, PlannerAmount>>(node.ports.size());
            for (Port port : node.ports) {
                long need = Math.multiplyExact(times, (long) port.source.amount());
                if (port.options.length == 1) {
                    int id = port.options[0];
                    if (!allowed(port, id) || stock[id] < need && !turn(port, id, need - stock[id]) || !take(id, need)) return 0;
                    supplies.add(Map.of(materials.get(id), PlannerAmount.of(need)));
                    continue;
                }
                var supply = new LinkedHashMap<K, PlannerAmount>(4);
                for (int k = 0; k < port.options.length && need > 0; k++) {
                    long there = left[mix.splits.get(port) + k], part = Math.min(need, there);
                    if (part == 0) continue;
                    if (!allowed(port, port.options[k]) || !take(port.options[k], part)) return 0;
                    supply.put(materials.get(port.options[k]), PlannerAmount.of(part));
                    again = Math.min(again, there / part);
                    need -= part;
                }
                if (need > 0) return 0;
                supplies.add(supply);
            }
            // The finished goods belong to the customer.
            for (int i = node == root ? 1 : 0; i < node.outputs.length; i++) put(node.outputs[i], Math.multiplyExact(times, node.yields[i]));
            steps.add(new Step<>(node.source, PlannerAmount.of(times), supplies));
            fold |= !node.multiples.isEmpty();
            return again;
        }

        private boolean allowed(Port port, int id) {
            var used = makers.get(id);
            return used == null || port.producers().containsAll(used);
        }

        /** Turns other members of its loop into the one that the input takes, the closest first. */
        private boolean turn(Port port, int wanted, long amount) {
            while (amount > 0) {
                int from = -1;
                List<FreeLoops.Conversion<Node>> path = null;
                for (int member : loops.members(wanted)) if (member != wanted && stock[member] > 0) {
                    var way = loops.path(member, wanted);
                    if (way == null || path != null && way.size() >= path.size()) continue;
                    path = way;
                    from = member;
                }
                if (path == null) return false;
                long some = Math.min(amount, stock[from]);
                var times = PlannerAmount.of(some);
                for (int i = 0; i < path.size(); i++) {
                    var each = path.get(i);
                    // Whoever takes what this recipe makes may have ruled it out.
                    Port taker = i + 1 < path.size() ? path.get(i + 1).recipe().ports.get(0) : port;
                    if (!taker.producers().contains(each.recipe()) || !allowed(each.recipe().ports.get(0), each.from()) || !take(each.from(), some)) return false;
                    put(each.to(), some);
                    steps.add(new Step<>(each.recipe().source, times, List.of(Map.of(materials.get(each.from()), times))));
                }
                amount -= some;
            }
            return true;
        }

        private boolean take(int id, long amount) {
            touch(id);
            stock[id] -= amount;
            least[id] = Math.min(least[id], stock[id]);
            return stock[id] >= 0;
        }

        private void put(int id, long amount) {
            touch(id);
            stock[id] = Math.addExact(stock[id], amount);
        }

        private void touch(int id) {
            if (isChanged.get(id)) return;
            isChanged.set(id);
            changed[changes++] = id;
            before[id] = least[id] = stock[id];
        }
    }

    /** Looks for a cheap plan in a large network, and keeps it if there is no better one yet. */
    private boolean quote() {
        quoted = true;
        if (rootTimes.bitLength() >= 40) return false;
        var all = mixture(false, null);
        if (all == null) return false;
        if (all.recipes.size() > MAX_PRICED) {
            // Most of it has nothing to do with the order, and it takes many rounds.
            var region = new Quote(all.balances, weights(all), limits(all), rootTimes.longValue(), true).region(MAX_REGION, MAX_CHOICES);
            var near = new HashSet<Node>();
            long[] known = draft ? runs(all) : null;
            for (Node node : all.recipes) {
                int column = all.columns.get(node);
                if (region.get(column) || known != null && known[column] > 0) near.add(node);
            }
            var part = mixture(false, near);
            if (part != null && (quote(part, true) || quote(part, false))) return true;
        }
        return quote(all, true) || quote(all, false);
    }

    private boolean quote(Mixture all, boolean sharing) {
        var quote = new Quote(all.balances, weights(all), limits(all), rootTimes.longValue(), sharing);
        long[] runs = quote.plan();
        if (runs == null) return false;
        var near = new HashSet<Node>();
        var chosen = quote.nearby(MAX_NEARBY, MAX_CHOICES);
        for (Node node : all.recipes) if (chosen.get(all.columns.get(node))) near.add(node);
        long[] known = draft ? runs(all) : null;
        if (known != null) for (Node node : all.recipes) if (known[all.columns.get(node)] > 0) near.add(node);
        var mix = mixture(false, near);
        if (mix == null) return false;
        thriftMix = mix;
        if (known != null && !quote.better(runs, known)) return false;
        long[] part = new long[mix.balances.size()];
        for (Node node : mix.recipes) {
            part[mix.columns.get(node)] = runs[all.columns.get(node)];
            for (Port port : node.ports) if (port.options.length > 1) {
                System.arraycopy(runs, all.splits.get(port), part, mix.splits.get(port), port.options.length);
            }
        }
        var plan = scheduled(mix, part);
        if (plan == null) return false;
        adopt(plan);
        return true;
    }

    private long[] weights(Mixture mix) {
        return mix.recipes.stream().mapToLong(node -> node == root ? 0 : book.weight(node.source)).toArray();
    }

    /** Whether the recipes can run that often, and without taking turns all the time. */
    private boolean orderly(long[] runs) {
        boolean before = turns;
        turns = false;
        var plan = scheduled(thriftMix, runs);
        boolean works = plan != null && (!turns || length(plan) <= Math.max(MAX_SPARE_STEPS, rounds == null ? 0 : length(rounds)));
        turns = before;
        return works;
    }

    private long[] limits(Mixture mix) {
        // Inputs with several options have rows of their own, without any stock.
        long[] limit = new long[mix.rows.size() + mix.splits.size()];
        mix.rows.forEach((material, row) -> limit[row] = capped(stocked(initialStock, material)));
        return limit;
    }

    /** How often the plan runs each recipe, or null if it uses some that are not part of {@code mix}. */
    private long[] runs(Mixture mix) {
        long[] runs = new long[mix.balances.size()];
        for (var round : rounds == null ? List.of(new Round<>(steps, PlannerAmount.ONE)) : rounds) for (var step : round.steps()) {
            Node node = nodes.get(step.recipe());
            long factor = 1;
            int[] ports = null;
            if (node != null && node.multiple) for (Node small : mix.recipes) for (var multiple : small.multiples) if (multiple.recipe() == node && ports == null) {
                node = small;
                factor = multiple.factor();
                ports = multiple.ports();
            }
            Integer column = node == null ? null : mix.columns.get(node);
            if (column == null) return null;
            long laps = capped(round.times());
            runs[column] += Math.multiplyExact(Math.multiplyExact(capped(step.times()), laps), factor);
            for (int i = 0; i < step.supplies().size(); i++) {
                Port port = node.ports.get(ports == null ? i : ports[i]);
                if (port.options.length > 1) for (int k = 0; k < port.options.length; k++) {
                    runs[mix.splits.get(port) + k] += Math.multiplyExact(laps, capped(step.supplies().get(i).getOrDefault(materials.get(port.options[k]), PlannerAmount.ZERO)));
                }
            }
        }
        return runs;
    }

    private int idOf(K material) {
        Integer id = ids.get(material);
        if (id == null) {
            id = materials.size();
            ids.put(material, id);
            materials.add(material);
            if (id == places.length) places = Arrays.copyOf(places, id * 2);
            places[id] = -1;
        }
        return id;
    }

    private Node nodeOf(Recipe<K> recipe) {
        Node node = nodes.get(recipe);
        if (node == null) nodes.put(recipe, node = new Node(recipe));
        return node;
    }

    private int place(int id) {
        if (places[id] < 0) places[id] = placed++;
        return places[id];
    }

    private PlannerAmount stocked(PlannerAmount[] stock, int id) { return at(stock, places[id]); }

    private static PlannerAmount at(PlannerAmount[] stock, int place) {
        return place >= 0 && place < stock.length && stock[place] != null ? stock[place] : PlannerAmount.ZERO;
    }

    private static PlannerAmount multiply(PlannerAmount amount, long by) {
        var result = amount.multiply(by);
        if (result.bitLength() > MAX_BITS) throw new ArithmeticException("Amount too large");
        return result;
    }

    private static PlannerAmount divide(PlannerAmount amount, long by) {
        return by == 1 ? amount : amount.divide(PlannerAmount.of(by));
    }

    private static PlannerAmount ceilDiv(PlannerAmount amount, long by) {
        return by == 1 ? amount : amount.ceilDiv(PlannerAmount.of(by));
    }

    private static long print(PlannerAmount amount) {
        return amount.fitsLong() ? amount.longValue()
            : mix(Double.doubleToLongBits(amount.doubleValue())) + amount.hashCode();
    }

    private static long capped(PlannerAmount amount) { return amount.fitsLong() ? amount.longValue() : Long.MAX_VALUE; }

    private static long mix(long value) {
        value = (value + 0x9E3779B97F4A7C15L ^ value >>> 30) * 0xBF58476D1CE4E5B9L;
        value = (value ^ value >>> 27) * 0x94D049BB133111EBL;
        return value ^ value >>> 31;
    }

    // Order-independent, so changing one entry updates the ledger's fingerprint in place.
    private static long entry(int place, PlannerAmount amount) {
        return amount.isZero() ? 0 : mix(mix(place + 1) + print(amount));
    }

    // Keep the book's answer even when a batch order turns out to need the full graph.
    private List<Recipe<K>> lookup(Input<K> input) {
        return known.computeIfAbsent(input, book::producing);
    }

    /** Solve independent batches before the direct pass commits to one producer. An empty answer proves a shortage. */
    private boolean directBatches() {
        if (root.outputs.length != 1) return false;
        if (root.ports.size() != 1) return false;
        Port order = root.ports.get(0);
        if (order.options.length != 1) return false;
        int product = order.options[0];
        var demand = rootTimes.multiply(order.source.amount());
        var need = demand.subtract(stocked(initialStock, product));
        if (need.signum() <= 0 || capped(need) > Batches.MAX_EXACT) return false;
        var recipes = lookup(order.source);
        if (recipes.size() < 2 || recipes.size() > maxRecipes) return false;
        int[] sizes = new int[recipes.size()];
        long[] weights = new long[recipes.size()];
        K raw = null;
        int units = 0;
        for (int i = 0; i < recipes.size(); i++) {
            var recipe = recipes.get(i);
            if (!recipe.output().equals(materials.get(product)) || !recipe.sides().isEmpty() || recipe.inputs().size() != 1
                || recipe.id().equals(root.source.id()) || book.picked(recipe)
                || recipe.yield() <= 0 || recipe.yield() > Batches.MAX_EXACT) return false;
            var input = recipe.inputs().get(0);
            if (input.options().size() != 1 || input.amount() <= 0) return false;
            sizes[i] = (int) recipe.yield();
            if (i == 0) {
                raw = input.options().get(0);
                if (raw.equals(recipe.output())) return false;
                units = input.amount();
            } else if (!raw.equals(input.options().get(0)) || (long) input.amount() * sizes[0] != (long) units * sizes[i]) return false;
        }
        var capacity = divide(stocked(initialStock, idOf(raw)).multiply(sizes[0]), units);
        for (int i = 0; i < recipes.size(); i++) {
            var recipe = recipes.get(i);
            if (!lookup(recipe.inputs().get(0)).isEmpty()) return false;
            weights[i] = book.weight(recipe);
        }
        // Every producer consumes the same raw material at the same rate. Only conclude a shortage
        // after ruling out all sources of that material, including feedback from the order itself.
        if (capacity.compareTo(need) < 0) return !root.source.output().equals(raw) && root.output != product;
        int[] times = Batches.cover(sizes, weights, need.intValue(), (int) Math.min(Integer.MAX_VALUE, capped(capacity)));
        if (times == null) return false;
        var result = new ArrayList<Step<K>>();
        for (int i = 0; i < times.length; i++) if (times[i] > 0) {
            var recipe = recipes.get(i);
            var used = PlannerAmount.of((long) times[i] * recipe.inputs().get(0).amount());
            result.add(new Step<>(recipe, PlannerAmount.of(times[i]), List.of(Map.of(raw, used))));
        }
        result.add(new Step<>(root.source, rootTimes, List.of(Map.of(materials.get(product), demand))));
        steps = List.copyOf(result);
        return true;
    }

    /**
     * Most orders need no search. Fix one producer per input, add up every demand on it before running it,
     * and drop a recipe that comes up short. Shared materials are expanded once however many recipes use them.
     */
    private void direct() {
        Visit visit = visits.peek();
        if (visit == null) {
            if (!order.isEmpty()) {
                Node blamed = settle();
                directActive = blamed != null && blamed != root && ++tries < MAX_DIRECT_TRIES;
                if (!directActive) return;
                blamed.rejected = true;
            }
            pass++;
            visited = 0;
            order.clear();
            visit(root);
        } else if (visit.next == visit.node.ports.size()) {
            visits.pop();
            visit.node.open = false;
            order.add(visit.node);
        } else {
            Port port = visit.node.ports.get(visit.next++);
            if (port.preferred == null) port.preferred = rank(port, PlannerAmount.ONE, initialStock);
            for (Node producer : port.preferred) {
                // Recipes still being visited are skipped, so the chosen routes cannot form a loop.
                boolean known = producer.seenBy == pass;
                if (producer.rejected || known && producer.open || hopeless(producer)) continue;
                port.chosen = producer;
                port.chosenBy = pass;
                if (!known) visit(producer);
                break;
            }
            if (visited > Math.max(MAX_DIRECT, maxRecipes)) directActive = false;
        }
    }

    private boolean hopeless(Node node) {
        if (node.hopeless == null) node.hopeless = affordable(node, initialStock, PlannerAmount.ONE).isZero();
        return node.hopeless;
    }

    private void visit(Node node) {
        node.seenBy = pass;
        node.open = true;
        node.demand = PlannerAmount.ZERO;
        Arrays.fill(node.demands, PlannerAmount.ZERO);
        visited++;
        visits.push(new Visit(node));
    }

    /** Returns the recipe that ran short, or null after publishing a complete plan. */
    private Node settle() {
        PlannerAmount[] stock = initialStock.clone();
        var result = new ArrayDeque<Step<K>>();
        for (int i = order.size() - 1; i >= 0; i--) {
            Node node = order.get(i);
            PlannerAmount times = node == root ? rootTimes : node.demand;
            if (times.isZero()) continue;
            var supplies = new ArrayList<Map<K, PlannerAmount>>(node.ports.size());
            for (Port port : node.ports) {
                PlannerAmount need = multiply(times, port.source.amount());
                Map<K, PlannerAmount> supply = new LinkedHashMap<>(4);
                for (int option : port.options) {
                    PlannerAmount taken = need.min(stocked(stock, option));
                    if (taken.isZero()) continue;
                    stock[places[option]] = stocked(stock, option).subtract(taken);
                    need = need.subtract(taken);
                    supply.put(materials.get(option), taken);
                }
                if (need.signum() > 0) {
                    Node producer = port.chosenBy == pass ? port.chosen : null;
                    if (producer == null) return node;
                    int serves = producer.serves(port);
                    producer.demands[serves] = producer.demands[serves].add(need);
                    producer.demand = producer.demand.max(ceilDiv(producer.demands[serves], producer.yields[serves]));
                    supply.merge(materials.get(producer.outputs[serves]), need, PlannerAmount::add);
                }
                supplies.add(supply);
            }
            result.push(new Step<>(node.source, times, supplies));
        }
        steps = List.copyOf(result);
        found();
        return null;
    }

    // Discard recipes that need something neither stocked nor makeable from stock, whatever the amounts.
    private void scan() {
        Node node = toScan.poll();
        if (node != null && scanned.size() < maxRecipes) {
            for (Port port : node.ports) {
                for (Node producer : port.producers()) {
                    // Cleared on discovery, then restored below once proven reachable.
                    if (producer.alive) {
                        producer.alive = false;
                        scanned.add(producer);
                        toScan.add(producer);
                    }
                }
            }
            return;
        }
        if (!detached) {
            detached = true;
            if (node != null) toScan.addFirst(node);
            return;
        }
        // Whatever was not expanded stays alive, since nothing is known about it.
        if (node != null) toScan.add(node);
        Set<Node> unknown = Collections.newSetFromMap(new IdentityHashMap<>());
        unknown.addAll(toScan);
        toScan.clear();
        reach(unknown);
        if (!scanned.get(0).alive) status = Status.MISSING;
        for (Node each : scanned) if (!unknown.contains(each)) {
            each.expanded = true;
            for (Port port : each.ports) port.producers().removeIf(producer -> !producer.alive);
        }
        if (unknown.isEmpty()) {
            boolean[] produced = new boolean[materials.size()];
            for (Node each : scanned) {
                if (each.alive && each != root) for (int output : each.outputs) if (output < produced.length) produced[output] = true;
            }
            rawMaterial = new boolean[materials.size()];
            for (int id = 0; id < rawMaterial.length; id++) rawMaterial[id] = !produced[id];
        }
        findMultiples();
        pruned = true;
    }

    /**
     * Leaves only those recipes alive whose inputs can all be had somehow. Nothing is known about the {@code unknown}
     * ones, so they stay. An input may name its producers itself, so it is met by them or by a material that is there.
     */
    private void reach(Set<Node> unknown) {
        int links = 0;
        for (int i = 0; i < scanned.size(); i++) {
            Node node = scanned.get(i);
            node.index = i;
            node.alive = false;
            if (!unknown.contains(node)) links += links(node);
        }
        var reach = new Reach(unknown, links);
        for (Node node : scanned) reach.add(node);
        for (int id = 0; id < materials.size(); id++) if (stocked(initialStock, id).signum() > 0) reach.open(id);
        while (reach.opened > 0) reach.next(reach.open[--reach.opened]);
    }

    private int links(Node node) {
        int links = 0;
        for (Port port : node.ports) links += port.options.length + port.producers().size();
        return links;
    }

    // The steps are methods of their own because Java compiles those long before it compiles a loop.
    private final class Reach {
        final Set<Node> unknown;
        // Which inputs wait for a material, or behind those for a recipe.
        final int[] waiting = new int[materials.size() + scanned.size()], port, next;
        final int[] lacks = new int[scanned.size()];
        // By link, as each input has at least one: the first link of the input, and for that one whether it is met.
        final boolean[] met;
        final int[] owner;
        final boolean[] there = new boolean[waiting.length];
        final int[] open = new int[waiting.length];
        int opened, link;

        Reach(Set<Node> unknown, int links) {
            this.unknown = unknown;
            port = new int[links];
            next = new int[links];
            met = new boolean[links];
            owner = new int[links];
            Arrays.fill(waiting, -1);
        }

        void open(int at) {
            if (there[at]) return;
            there[at] = true;
            open[opened++] = at;
        }

        void add(Node node) {
            if (unknown.contains(node) || node.ports.isEmpty()) {
                open(materials.size() + node.index);
                return;
            }
            lacks[node.index] = node.ports.size();
            for (Port each : node.ports) {
                int first = link;
                for (int option : each.options) await(node, first, option);
                for (Node producer : each.producers()) await(node, first, materials.size() + producer.index);
            }
        }

        private void await(Node node, int first, int at) {
            port[link] = first;
            owner[link] = node.index;
            next[link] = waiting[at];
            waiting[at] = link++;
        }

        void next(int at) {
            if (at >= materials.size()) {
                Node node = scanned.get(at - materials.size());
                node.alive = true;
                // Side products are there for everyone, also for inputs which do not name this recipe.
                if (!unknown.contains(node)) for (int i = 1; i < node.outputs.length; i++) open(node.outputs[i]);
            }
            for (int i = waiting[at]; i >= 0; i = next[i]) if (!met[port[i]]) {
                met[port[i]] = true;
                if (--lacks[owner[i]] == 0) open(materials.size() + owner[i]);
            }
        }
    }

    /**
     * Running a recipe for five at a time is the same as running the one for a single piece five times. So whatever can
     * be done or proven with it can be without, and {@link #fold} puts the larger one back into the plan.
     */
    private void findMultiples() {
        findMultiples(null);
        if (!sided) return;
        var conversions = new ArrayList<FreeLoops.Conversion<Node>>();
        for (Node node : scanned) {
            var conversion = conversion(node);
            if (conversion != null) conversions.add(conversion);
        }
        if (conversions.isEmpty()) return;
        var turned = new BitSet();
        for (var each : conversions) {
            turned.set(each.from());
            turned.set(each.to());
        }
        var uses = new ArrayList<FreeLoops.Conversion<Node>>();
        var known = new LongOpenHashSet();
        for (Node node : scanned) addUses(node, turned, known, uses);
        loops = new FreeLoops<>(materials.size(), conversions, uses);
        if (loops.isEmpty()) loops = null;
        else {
            for (var each : conversions) each.recipe().turns = loops.contains(each.from()) && loops.of(each.from()) == loops.of(each.to());
            findMultiples(loops);
        }
    }

    private void findMultiples(FreeLoops<Node> loops) {
        // Hardly any recipe has another one like it.
        long[] keys = new long[scanned.size()];
        var once = new LongOpenHashSet();
        var twice = new LongOpenHashSet();
        for (int k = 0; k < keys.length; k++) {
            keys[k] = likeness(loops, scanned.get(k));
            if (keys[k] != 0 && !once.add(keys[k])) twice.add(keys[k]);
        }
        var alike = new HashMap<Long, List<Node>>();
        if (!twice.isEmpty()) for (int k = 0; k < keys.length; k++) if (keys[k] != 0 && twice.contains(keys[k])) {
            alike.computeIfAbsent(keys[k], ignored -> new ArrayList<>(2)).add(scanned.get(k));
        }
        for (var group : alike.values()) if (group.size() > 1) {
            group.sort(Comparator.comparingLong(node -> node.yields[0]));
            var kept = new ArrayList<Node>();
            for (Node node : group) {
                boolean found = false;
                for (Node small : kept) {
                    var multiple = multiple(node, small, loops);
                    if (multiple == null) continue;
                    found = true;
                    if (loops == null) {
                        node.multiple = true;
                        if (small.multiples.isEmpty()) small.multiples = new ArrayList<>(1);
                        small.multiples.add(0, multiple);
                    } else {
                        node.loopMultiple = true;
                        if (small.loopMultiples.isEmpty()) small.loopMultiples = new ArrayList<>(1);
                        small.loopMultiples.add(0, multiple);
                    }
                    break;
                }
                // Many similar ones are not worth comparing all with each other.
                if (!found && kept.size() < 8) kept.add(node);
            }
        }
    }

    /** The same for recipes that may be multiples of each other, or 0 if it does not matter. */
    private long likeness(FreeLoops<Node> loops, Node node) {
        if (node == root || !node.alive || !node.expanded || node.multiple || loops != null && !goesRound(loops, node)) return 0;
        long key = 0;
        for (int output : node.outputs) key += mix(same(loops, output) * 2L + 1);
        for (Port port : node.ports) key += mix((port.options.length == 1 ? same(loops, port.options[0]) : Arrays.hashCode(port.options)) * 2L);
        return key == 0 ? 1 : key;
    }

    /** What the recipe turns into what, one for one and without anything else, or null. */
    private FreeLoops.Conversion<Node> conversion(Node node) {
        if (node == root || !node.alive || !node.expanded || node.outputs.length != 1 || node.yields[0] != 1 || node.ports.size() != 1) return null;
        Port port = node.ports.get(0);
        if (port.options.length != 1 || port.source.amount() != 1 || port.options[0] == node.output) return null;
        return new FreeLoops.Conversion<>(port.options[0], node.output, node);
    }

    /** Adds what the recipe hands back for an input besides what it makes. */
    private void addUses(Node node, BitSet turned, LongOpenHashSet known, List<FreeLoops.Conversion<Node>> uses) {
        if (node.alive && node.expanded) for (int i = 1; i < node.outputs.length; i++) if (turned.get(node.outputs[i])) {
            for (Port port : node.ports) if (port.options.length == 1 && port.source.amount() == node.yields[i] && turned.get(port.options[0])) {
                if (known.add((long) port.options[0] << 32 | node.outputs[i])) uses.add(new FreeLoops.Conversion<>(port.options[0], node.outputs[i], null));
            }
        }
    }

    private boolean goesRound(FreeLoops<Node> loops, Node node) {
        for (int i = 1; i < node.outputs.length; i++) if (loops.contains(node.outputs[i])) return true;
        return false;
    }

    private static int same(FreeLoops<?> loops, int material) { return loops == null ? material : loops.of(material); }

    private Multiple<Node> multiple(Node large, Node small, FreeLoops<Node> loops) {
        if (loops != null && loops.contains(large.output)) return null;
        long unit = small.makes(large.output);
        long factor = unit == 0 ? 0 : large.yields[0] / unit;
        if (factor < 1 || large.outputs.length != small.outputs.length || large.ports.size() != small.ports.size()) return null;
        // What goes round has to come back in full.
        var round = new HashMap<Integer, Long>();
        for (int i = 0; i < large.outputs.length; i++) {
            int output = large.outputs[i];
            if (loops != null && loops.contains(output)) {
                long each = 0;
                for (int k = 0; k < small.outputs.length; k++) if (loops.of(small.outputs[k]) == loops.of(output)) each += small.yields[k];
                if (each != large.yields[i] || round.putIfAbsent(loops.of(output), each) != null) return null;
                continue;
            }
            long each = small.makes(output);
            if (each == 0 || large.yields[i] % each != 0 || large.yields[i] / each != factor) return null;
        }
        int[] ports = new int[large.ports.size()];
        var free = new BitSet();
        free.set(0, ports.length);
        for (int i = 0; i < ports.length; i++) {
            Port port = large.ports.get(i);
            boolean loop = loops != null && port.options.length == 1 && loops.contains(port.options[0]);
            if (loop && !Long.valueOf(port.source.amount()).equals(round.remove(loops.of(port.options[0])))) return null;
            int match = free.nextSetBit(0);
            while (match >= 0 && !(loop ? sameLoop(port, small.ports.get(match), loops) : same(port, small.ports.get(match), factor))) {
                match = free.nextSetBit(match + 1);
            }
            if (match < 0) return null;
            free.clear(match);
            ports[i] = match;
        }
        return round.isEmpty() ? new Multiple<>(large, factor, ports) : null;
    }

    private boolean sameLoop(Port large, Port small, FreeLoops<Node> loops) {
        return small.options.length == 1 && small.source.amount() == large.source.amount() && loops.of(small.options[0]) == loops.of(large.options[0]);
    }

    private boolean same(Port large, Port small, long factor) {
        long amount = small.source.amount();
        return large.source.amount() % amount == 0 && large.source.amount() / amount == factor && Arrays.equals(large.options, small.options)
            && large.producers().size() == small.producers().size() && large.producers().containsAll(small.producers());
    }

    /** Runs the larger recipe instead where several executions in a row are the same as one of it. */
    private List<Step<K>> fold(List<Step<K>> plan) {
        boolean any = false;
        for (var step : plan) {
            Node node = nodes.get(step.recipe());
            any |= node != null && !node.multiples.isEmpty();
        }
        if (!any) return List.copyOf(plan);
        var result = new ArrayList<Step<K>>(plan.size());
        for (var step : plan) {
            Node node = nodes.get(step.recipe());
            if (node == null || node.multiples.isEmpty()) {
                result.add(step);
                continue;
            }
            PlannerAmount left = step.times();
            var rest = new ArrayList<Map<K, PlannerAmount>>();
            for (var supply : step.supplies()) rest.add(new LinkedHashMap<>(supply));
            var batches = batches(node, left);
            for (int m = 0; m < node.multiples.size(); m++) {
                var multiple = node.multiples.get(m);
                PlannerAmount times = batches[m];
                if (times.isZero()) continue;
                var supplies = new ArrayList<Map<K, PlannerAmount>>();
                for (int i = 0; i < multiple.ports().length; i++) {
                    PlannerAmount need = multiply(times, multiple.recipe().source.inputs().get(i).amount());
                    var supply = new LinkedHashMap<K, PlannerAmount>();
                    for (var each = rest.get(multiple.ports()[i]).entrySet().iterator(); need.signum() > 0; ) {
                        var source = each.next();
                        PlannerAmount used = need.min(source.getValue());
                        supply.put(source.getKey(), used);
                        need = need.subtract(used);
                        if (used.equals(source.getValue())) each.remove();
                        else source.setValue(source.getValue().subtract(used));
                    }
                    supplies.add(supply);
                }
                result.add(new Step<>(multiple.recipe().source, times, supplies));
                left = left.subtract(multiply(times, multiple.factor()));
            }
            if (left.signum() > 0) result.add(new Step<>(step.recipe(), left, rest));
        }
        return List.copyOf(result);
    }

    /** How often to run each of the multiples. The recipe itself does the rest. */
    private PlannerAmount[] batches(Node node, PlannerAmount total) {
        var result = new PlannerAmount[node.multiples.size()];
        if (total.fitsLong()) {
            long[] times = batches(node).split(total.longValue());
            for (int m = 0; m < result.length; m++) result[m] = PlannerAmount.of(times[m]);
            return result;
        }
        for (int m = 0; m < result.length; m++) {
            long factor = node.multiples.get(m).factor();
            result[m] = factor == 1 ? PlannerAmount.ZERO : divide(total, factor);
            total = total.subtract(multiply(result[m], factor));
        }
        return result;
    }

    private Batches batches(Node node) {
        if (node.batches == null) {
            int count = node.multiples.size();
            long[] factors = new long[count + 1], weights = new long[count + 1];
            for (int m = 0; m < count; m++) {
                factors[m] = node.multiples.get(m).factor();
                weights[m] = book.weight(node.multiples.get(m).recipe().source);
            }
            factors[count] = 1;
            weights[count] = book.weight(node.source);
            node.batches = new Batches(factors, weights);
        }
        return node.batches;
    }

    private State open(State from, Node node, PlannerAmount times, Fire parent, int serves, PlannerAmount surplus) {
        Fire fire = new Fire(node, times, parent, serves);
        Task tasks = new Task(fire, -1, null, surplus, 0, null, from.tasks);
        // Inputs with fewer alternatives first, so flexible ones cannot take what they need.
        for (int slot : node.slots) {
            Port port = node.ports.get(slot);
            tasks = new Task(fire, slot, port, multiply(times, port.source.amount()), 0, null, tasks);
        }
        return new State(tasks, from.stock, from.stockHash, from.uses, from.done);
    }

    private void search() {
        State now = state;
        state = null;
        if (now == null) {
            Choice choice = choices.poll();
            if (choice == null) {
                if (skipped || (incomplete || sided) && mixes == 0) refine();
                else if (incomplete || sided) giveUp();
                else status = Status.MISSING;
                return;
            }
            PlannerAmount amount = choice.amounts[choice.next++];
            if (choice.next < choice.amounts.length) choices.push(choice);
            state = take(choice.state, amount);
            return;
        }
        Task task = now.tasks;
        if (task == null) {
            finish(now);
            return;
        }
        if (task.port == null) {
            PlannerAmount[] stock = now.stock;
            long hash = now.stockHash;
            Node made = task.owner.node;
            for (int i = 0; i < made.outputs.length; i++) {
                PlannerAmount left = i == task.owner.serves ? task.need : multiply(task.owner.times, made.yields[i]);
                if (left.isZero()) continue;
                int output = place(made.outputs[i]);
                stock = Arrays.copyOf(stock, Math.max(stock.length, output + 1));
                hash -= entry(output, at(stock, output));
                stock[output] = at(stock, output).add(left);
                hash += entry(output, stock[output]);
            }
            state = new State(task.next, stock, hash, now.uses, new Done(task.owner, now.done));
            return;
        }
        if (task.need.isZero()) {
            state = now.at(task.next);
            return;
        }
        if (task.source == 0) {
            // The same work with the same ledger was already explored, or still is.
            long fingerprint = mix(task.hash() + now.stockHash);
            if (previousSeen.contains(fingerprint) || !seen.add(fingerprint)) return;
            if (seen.size() >= MAX_SEEN / 2) {
                previousSeen.clear();
                LongOpenHashSet swap = previousSeen;
                previousSeen = seen;
                seen = swap;
            }
        }
        int options = task.port.options.length;
        if (task.source == options && task.order == null) {
            state = now.at(task.with(task.need, options, rank(task.port, task.need, now.stock)));
            return;
        }
        PlannerAmount most;
        if (task.source < options) {
            most = task.need.min(stocked(now.stock, task.port.options[task.source]));
        } else if (task.source - options < task.order.size()) {
            Node node = task.order.get(task.source - options);
            most = task.owner.uses(node.source.id()) ? PlannerAmount.ZERO
                : affordable(node, now.stock, ceilDiv(task.need, node.yield(task.port)));
            if (most.signum() > 0 && task.owner.depth >= MAX_DEPTH) {
                incomplete = true;
                most = PlannerAmount.ZERO;
            }
        } else {
            return;
        }
        // Holding back stock only helps when another material can stand in for it.
        if (most.signum() <= 0 || task.source < options && options == 1) {
            state = take(now, most);
            return;
        }
        PlannerAmount[] amounts = amounts(now, most);
        if (amounts.length == 0) return;
        if (amounts.length > 1) choices.push(new Choice(now, amounts));
        state = take(now, amounts[0]);
    }

    /** Start over with a finer choice of split amounts, or give up. Weighs all routes together before that. */
    private void refine() {
        if (mixes == 0) mixing = true;
        if (++detail == (partial ? 2 : MAX_WORK.length)) {
            giveUp();
            return;
        }
        work = 0;
        skipped = false;
        choices.clear();
        seen.clear();
        previousSeen.clear();
        state = start;
    }

    /**
     * Large amounts can be split in far more ways than the search can try, so on its own it could never tell that
     * materials are missing. But often one of them is short however the rest is split, which can be proven with exact
     * numbers. The proof allows for anything the search might do and more, so it holds for the search as well.
     * If there is a plan after all, it is kept in case the search finds none.
     */
    private void prove() {
        if (proof == null) proof = shortage(fineProof);
        if (proof != null && !proof.hasPlan() && proof.step()) {
            // Plans with the smallest batches are often found much faster if the stock is just enough, so look for one
            // before going on. Easy orders do not get here, as they are better off with fewer executions.
            if (sided && !fineProof && !fineProofTried && proof.effort() > FIRST_PROOF_EFFORT) {
                pausedProof = proof;
                proof = null;
                fineProof = true;
            }
            return;
        }
        if (proof != null && proof.hasPlan()) {
            var plan = loops == null && links.isEmpty() ? proof.plan() : expand(proof.plan());
            spare = plan == null ? null : adopt(plan);
            if (spare == null && loops != null) {
                // Once more in the usual way.
                loops = null;
                proof = pausedProof = null;
                fineProof = fineProofTried = false;
                return;
            }
        }
        else if (proof != null && !fineProof && proof.status() == Solver.Status.IMPOSSIBLE) status = Status.MISSING;
        proof = null;
        // Whole batches are the usual reason why there is neither a plan nor a proof.
        boolean open = sided && spare == null && status == Status.RUNNING;
        fineProofTried |= fineProof;
        if (open && pausedProof != null) {
            proof = pausedProof;
            fineProof = false;
        } else if (open && !fineProofTried) fineProof = true;
        else proofTried = true;
        pausedProof = null;
        // The search is no good at using what others leave behind, so it is not worth waiting for.
        if (sided && spare != null) giveUp();
    }

    private void giveUp() {
        rounds = spare;
        if (spare != null) found();
        else status = Status.LIMIT;
    }

    /** The plan as steps, or null if it is too long or does something this planner must not do. */
    private List<Round<K>> adopt(Plan<Object, Node> plan) {
        var makers = new HashMap<Object, Set<Node>>();
        long length = 0, written = 0;
        for (var round : plan.rounds()) {
            written += round.steps().size();
            length += round.times().bitLength() > 16 ? MAX_ROUND_STEPS : round.times().longValue() * round.steps().size();
            if (written > MAX_ROUND_STEPS || !sided && length > MAX_SPARE_STEPS) return null;
            for (var step : round.steps()) makers.computeIfAbsent(step.process().output, key -> new HashSet<>()).add(step.process());
        }
        // Short plans are written out, as not everyone can deal with rounds.
        boolean flat = length <= MAX_SPARE_STEPS;
        var result = new ArrayList<Round<K>>();
        PlannerAmount[] stock = Arrays.copyOf(initialStock, Math.max(initialStock.length, placed + materials.size()));
        // Valid for the places in changed.
        PlannerAmount[] before = new PlannerAmount[stock.length], least = new PlannerAmount[stock.length];
        int[] changed = new int[stock.length];
        var order = new ArrayList<Map<K, PlannerAmount>>();
        for (Port ignored : root.ports) order.add(new LinkedHashMap<>());
        for (var round : plan.rounds()) for (long lap = flat ? round.times().longValue() : 1; lap > 0; lap--) {
            PlannerAmount laps = flat ? PlannerAmount.ONE : PlannerAmount.of(round.times());
            // What there was of everything that changes, and the least there was in between.
            int changes = 0;
            var steps = new ArrayList<Step<K>>(round.steps().size());
            for (var step : round.steps()) {
                Node node = step.process();
                PlannerAmount times = PlannerAmount.of(step.times());
                var supplies = new ArrayList<Map<K, PlannerAmount>>(node.ports.size());
                for (int i = 0; i < node.ports.size(); i++) {
                    Port port = node.ports.get(i);
                    boolean single = !last(node) && step.used().get(i).size() == 1;
                    Map<K, PlannerAmount> supply = last(node) ? order.get(i) : single ? null : new LinkedHashMap<>();
                    for (var used : step.used().get(i).entrySet()) {
                        int material = (Integer) used.getKey();
                        // The player may have ruled out some of the recipes for this input.
                        if (port.allowedFor != plan || port.allowed != material) {
                            if (!port.accepts(material) || !port.producers().containsAll(makers.getOrDefault(material, Set.of()))) return null;
                            port.allowedFor = plan;
                            port.allowed = material;
                        }
                        PlannerAmount amount = PlannerAmount.of(used.getValue());
                        if (single) supply = Map.of(materials.get(material), amount);
                        else supply.merge(materials.get(material), last(node) ? amount.multiply(laps) : amount, PlannerAmount::add);
                        int place = place(material);
                        if (before[place] == null) {
                            before[place] = at(stock, place);
                            changed[changes++] = place;
                        }
                        stock[place] = at(stock, place).subtract(amount);
                        if (stock[place].signum() < 0) return null;
                        if (least[place] == null || stock[place].compareTo(least[place]) < 0) least[place] = stock[place];
                    }
                    supplies.add(supply);
                }
                // The order runs once, at the end. Its product belongs to the customer, so it is not there for others.
                if (last(node)) continue;
                for (int i = node == root ? 1 : 0; i < node.outputs.length; i++) {
                    int place = place(node.outputs[i]);
                    if (before[place] == null) {
                        before[place] = at(stock, place);
                        changed[changes++] = place;
                    }
                    stock[place] = at(stock, place).add(multiply(times, node.yields[i]));
                }
                steps.add(new Step<>(node.source, times, supplies));
            }
            if (!laps.equals(PlannerAmount.ONE)) {
                // Every lap changes the stock by the same. So if the first one works, only the last one can fail.
                PlannerAmount more = laps.subtract(PlannerAmount.ONE);
                for (int i = 0; i < changes; i++) {
                    int place = changed[i];
                    if (stock[place].equals(before[place])) continue;
                    PlannerAmount change = stock[place].subtract(before[place]).multiply(more);
                    if (change.signum() < 0 && least[place].add(change).signum() < 0) return null;
                    stock[place] = stock[place].add(change);
                }
            }
            for (int i = 0; i < changes; i++) before[changed[i]] = least[changed[i]] = null;
            if (!steps.isEmpty()) result.add(new Round<>(fold(steps), laps));
        }
        if (last(root)) result.add(new Round<>(List.of(new Step<>(root.source, rootTimes, order)), PlannerAmount.ONE));
        return List.copyOf(result);
    }

    /** Whether this is the order, and can wait until everything else is done because nothing comes back from it. */
    private boolean last(Node node) { return node == root && root.outputs.length == 1; }

    /** Whether prices prove that materials are missing. Like {@link #shortage}, allows for more than the search does. */
    private boolean priced(int rounds) {
        // Prices of things that are made together are not that easy to tell.
        if (sided || rootTimes.bitLength() > MAX_PROOF_BITS) return false;
        // Recipes which were not looked up could make up for anything.
        for (Node node : scanned) if (node.alive && !node.expanded) return false;
        var processes = new ArrayList<ShortageProof.Process>();
        traded = new ArrayList<>();
        ShortageProof.Process order = null;
        for (Node node : scanned) if (node.alive) {
            int[][] options = new int[node.ports.size()][];
            long[] amounts = new long[options.length];
            for (int i = 0; i < options.length; i++) {
                Port port = node.ports.get(i);
                options[i] = IntStream.concat(Arrays.stream(port.options), port.producers().stream().mapToInt(maker -> maker.output))
                    .distinct().toArray();
                if (options[i].length == 0) return false;
                amounts[i] = port.source.amount();
            }
            var process = new ShortageProof.Process(node.output, node.source.yield(), options, amounts);
            if (node == root) order = process;
            // What the order makes could only matter to something that it needs itself.
            if (node != root) {
                processes.add(process);
                traded.add(node);
            }
            else for (Node other : scanned) for (Port port : other.ports) {
                if (Arrays.stream(port.options).anyMatch(option -> option == root.output)) return false;
            }
        }
        var stock = new BigInteger[materials.size()];
        for (int id = 0; id < stock.length; id++) stock[id] = stocked(initialStock, id).toBigInteger();
        boolean missing = new ShortageProof(processes, order, rootTimes.toBigInteger(), stock).find(rounds);
        processes.add(order);
        traded.add(root);
        market = processes;
        return missing;
    }

    /** Null if there is no point in trying. */
    private Solver<Object, Node> shortage(boolean fine) {
        if (rootTimes.bitLength() > MAX_PROOF_BITS) return null;
        // Recipes which were not looked up could make up for anything.
        for (Node node : scanned) if (node.alive && !node.expanded) return null;
        var problem = Dispensatio.<Object, Node>problem();
        findLinks();
        var stock = new LinkedHashMap<Integer, PlannerAmount>();
        for (int id = 0; id < materials.size(); id++) {
            PlannerAmount amount = stocked(initialStock, id);
            if (amount.signum() > 0) stock.merge(same(loops, id), amount, PlannerAmount::add);
        }
        stock.forEach((id, amount) -> problem.stock(id, amount.toBigInteger()));
        problem.demand(root, rootTimes.toBigInteger());
        if (!last(root)) problem.stock(PERMIT, rootTimes.toBigInteger());
        var smallest = fine ? smallest() : Map.<Integer, Long>of();
        for (Node node : scanned) if (node.alive && !node.multiple && !(loops != null && (node.loopMultiple || node.turns)) && links.get(node.output) != node && (!fine || node == root || node.source.yield() <= smallest.get(node.output))) {
            var process = problem.process(node, 1);
            for (Port port : node.ports) {
                if (port.options.length == 1 && links.containsKey(port.options[0])) {
                    int material = port.options[0];
                    long amount = port.source.amount();
                    for (Node link = links.get(material); link != null; link = links.get(material)) {
                        amount *= link.ports.get(0).source.amount();
                        material = link.ports.get(0).options[0];
                    }
                    process.input(amount, Set.of(same(loops, material)));
                    continue;
                }
                var options = new HashSet<Object>();
                for (int option : port.options) options.add(same(loops, option));
                for (Node producer : port.producers()) options.add(same(loops, producer.outputs[producer.serves(port)]));
                process.input(port.source.amount(), options);
            }
            // The order itself counts apart from its product, which others may need as well.
            // And it runs as often as ordered, not more often for the sake of what it makes on the side.
            if (node == root && !last(root)) process.input(1, List.of(PERMIT));
            if (node == root) process.output(root, 1);
            var made = new LinkedHashMap<Integer, Long>();
            for (int i = 0; i < node.outputs.length; i++) made.merge(same(loops, node.outputs[i]), node.yields[i], Math::addExact);
            made.forEach(process::output);
            process.add();
        }
        return problem.build().solver(PROOF_LIMITS);
    }

    private void findLinks() {
        links.clear();
        if (!sided) return;
        var makers = new HashMap<Integer, Node>();
        var several = new BitSet();
        for (Node node : scanned) if (node.alive && !node.multiple) {
            for (int output : node.outputs) if (makers.putIfAbsent(output, node) != null || node.outputs.length > 1) several.set(output);
            for (Port port : node.ports) if (port.options.length > 1) for (int option : port.options) several.set(option);
        }
        makers.forEach((material, node) -> {
            if (several.get(material) || node == root || node.yields[0] != 1 || node.ports.size() != 1 || node.ports.get(0).options.length != 1
                || stocked(initialStock, material).signum() > 0
                || loops != null && (loops.contains(material) || loops.contains(node.ports.get(0).options[0]))) return;
            // Not round in circles, and not beyond what can be counted.
            double amount = 1;
            int at = material;
            for (Node link = node; link != null; link = links.get(at)) {
                amount *= link.ports.get(0).source.amount();
                at = link.ports.get(0).options[0];
                if (at == material || amount > MAX_LINKED) return;
            }
            links.put(material, node);
        });
        // Chains were only checked towards their beginning, which may have grown since.
        for (int material : List.copyOf(links.keySet())) {
            double amount = 1;
            int at = material;
            for (Node link = links.get(at); link != null; link = links.get(at)) {
                amount *= link.ports.get(0).source.amount();
                at = link.ports.get(0).options[0];
            }
            if (amount > MAX_LINKED) {
                links.clear();
                return;
            }
        }
        // An input may refuse the recipe. Then the usual way finds out.
        for (Node node : scanned) if (node.alive) for (Port port : node.ports) if (port.options.length == 1) {
            Node link = links.get(port.options[0]);
            if (link != null && !port.producers().contains(link)) {
                links.clear();
                return;
            }
        }
    }

    /** Makes what a step needs from the beginning of its chain, together with what earlier steps needed if possible. */
    private void link(int material, BigInteger amount, List<Plan.Step<Object, Node>> steps, Map<Node, Integer> linked, Map<Integer, Integer> lastMade) {
        var chain = new ArrayDeque<Node>();
        var amounts = new ArrayDeque<BigInteger>();
        for (Node link = links.get(material); link != null; link = links.get(link.ports.get(0).options[0])) {
            chain.push(link);
            amounts.push(amount);
            amount = amount.multiply(BigInteger.valueOf(link.ports.get(0).source.amount()));
        }
        while (!chain.isEmpty()) {
            Node link = chain.pop();
            BigInteger times = amounts.pop();
            Port port = link.ports.get(0);
            Integer at = linked.get(link);
            // Whatever was there later without being made in between was there before as well.
            boolean together = at != null && lastMade.getOrDefault(port.options[0], -1) < at;
            if (together) times = times.add(steps.get(at).times());
            var step = new Plan.Step<Object, Node>(link, times, List.of(Map.of(port.options[0], times.multiply(BigInteger.valueOf(port.source.amount())))));
            if (together) steps.set(at, step);
            else {
                linked.put(link, at = steps.size());
                steps.add(step);
            }
            lastMade.merge(link.output, at, Math::max);
        }
    }

    /** Puts the chains and the turns of free loops into a plan that was made without them, or null if that is not possible. */
    private Plan<Object, Node> expand(Plan<Object, Node> plan) {
        var held = new HashMap<Integer, BigInteger>();
        for (int id = 0; id < materials.size(); id++) {
            if (loops != null && loops.contains(id) && stocked(initialStock, id).signum() > 0) held.put(id, stocked(initialStock, id).toBigInteger());
        }
        var result = new ArrayList<Plan.Round<Object, Node>>();
        for (var whole : plan.rounds()) for (var round : enlarge(whole)) {
            var before = new HashMap<>(held);
            var steps = new ArrayList<Plan.Step<Object, Node>>();
            var linked = new HashMap<Node, Integer>();
            var lastMade = new HashMap<Integer, Integer>();
            for (var step : round.steps()) {
                Node node = step.process();
                var used = new ArrayList<Map<Object, BigInteger>>(step.used());
                for (int i = 0; i < node.ports.size(); i++) {
                    Port port = node.ports.get(i);
                    if (port.options.length == 1 && links.containsKey(port.options[0])) {
                        BigInteger amount = step.times().multiply(BigInteger.valueOf(port.source.amount()));
                        link(port.options[0], amount, steps, linked, lastMade);
                        used.set(i, Map.of(port.options[0], amount));
                        continue;
                    }
                    if (loops == null) continue;
                    var supply = new LinkedHashMap<Object, BigInteger>();
                    for (var each : step.used().get(i).entrySet()) {
                        if (!(each.getKey() instanceof Integer material) || !loops.contains(material)) supply.put(each.getKey(), each.getValue());
                        else if (!draw(port, material, each.getValue(), held, supply, steps)) return null;
                    }
                    used.set(i, supply);
                }
                steps.add(new Plan.Step<>(node, step.times(), used));
                // The finished goods belong to the customer.
                for (int i = node == root ? 1 : 0; i < node.outputs.length; i++) lastMade.put(node.outputs[i], steps.size() - 1);
                if (loops != null) for (int i = node == root ? 1 : 0; i < node.outputs.length; i++) if (loops.contains(node.outputs[i])) {
                    held.merge(node.outputs[i], step.times().multiply(BigInteger.valueOf(node.yields[i])), BigInteger::add);
                }
            }
            if (round.times().compareTo(BigInteger.ONE) > 0) {
                // The next lap starts like this one.
                for (var each : before.entrySet()) {
                    BigInteger missing = each.getValue().subtract(held.getOrDefault(each.getKey(), BigInteger.ZERO));
                    if (missing.signum() > 0 && !turn(each.getKey(), missing, held, before, steps)) return null;
                }
                BigInteger more = round.times().subtract(BigInteger.ONE);
                held.replaceAll((id, amount) -> amount.add(amount.subtract(before.getOrDefault(id, BigInteger.ZERO)).multiply(more)));
            }
            result.add(new Plan.Round<>(steps, round.times()));
        }
        return new Plan<>(result, plan.cost(), plan.remaining());
    }

    /** Takes what a plan without turns calls {@code material} from the members of its loop that the input accepts. */
    private boolean draw(Port port, int material, BigInteger amount, Map<Integer, BigInteger> held, Map<Object, BigInteger> supply,
                         List<Plan.Step<Object, Node>> steps) {
        int wanted = -1;
        for (int option : port.options) if (loops.of(option) == material) {
            if (wanted < 0) wanted = option;
            BigInteger taken = amount.min(held.getOrDefault(option, BigInteger.ZERO));
            if (taken.signum() <= 0) continue;
            held.merge(option, taken.negate(), BigInteger::add);
            supply.merge(option, taken, BigInteger::add);
            amount = amount.subtract(taken);
        }
        if (amount.signum() == 0) return true;
        if (wanted < 0 || !turn(wanted, amount, held, Map.of(), steps)) return false;
        held.merge(wanted, amount.negate(), BigInteger::add);
        supply.merge(wanted, amount, BigInteger::add);
        return true;
    }

    /** Turns other members of its loop into {@code wanted}, except for what has to be kept of them. */
    private boolean turn(int wanted, BigInteger amount, Map<Integer, BigInteger> held, Map<Integer, BigInteger> kept,
                         List<Plan.Step<Object, Node>> steps) {
        while (true) {
            // The closest one first.
            int from = -1;
            List<FreeLoops.Conversion<Node>> path = null;
            for (int member : loops.members(wanted)) {
                BigInteger there = held.get(member);
                if (member == wanted || there == null || there.compareTo(kept.getOrDefault(member, BigInteger.ZERO)) <= 0) continue;
                var way = loops.path(member, wanted);
                if (way == null || path != null && way.size() >= path.size()) continue;
                path = way;
                from = member;
            }
            if (path == null) return false;
            BigInteger taken = amount.min(held.get(from).subtract(kept.getOrDefault(from, BigInteger.ZERO)));
            for (var each : path) steps.add(new Plan.Step<>(each.recipe(), taken, List.of(Map.of(each.from(), taken))));
            held.merge(from, taken.negate(), BigInteger::add);
            held.merge(wanted, taken, BigInteger::add);
            amount = amount.subtract(taken);
            if (amount.signum() == 0) return true;
        }
    }

    /** The same with larger recipes, so that several laps become one and free loops are turned less often. */
    private List<Plan.Round<Object, Node>> enlarge(Plan.Round<Object, Node> round) {
        if (loops == null || round.times().equals(BigInteger.ONE)) return List.of(round);
        var factors = new TreeSet<Long>(Comparator.reverseOrder());
        for (var step : round.steps()) for (var multiple : step.process().loopMultiples) factors.add(multiple.factor());
        if (factors.isEmpty() || comesBack(round)) return List.of(round);
        var result = new ArrayList<Plan.Round<Object, Node>>();
        BigInteger left = round.times();
        for (long factor : factors) {
            BigInteger[] laps = left.divideAndRemainder(BigInteger.valueOf(factor));
            if (factor == 1 || laps[0].signum() == 0) continue;
            var steps = new ArrayList<Plan.Step<Object, Node>>();
            for (var step : round.steps()) {
                var larger = enlarge(step, factor);
                if (larger == null) break;
                steps.add(larger);
            }
            if (steps.size() < round.steps().size()) continue;
            result.add(new Plan.Round<>(steps, laps[0]));
            left = laps[1];
        }
        if (left.signum() > 0) result.add(new Plan.Round<>(round.steps(), left));
        return result;
    }

    /** Whether a lap takes anything but free loops that it only makes afterwards. Then laps cannot be put together. */
    private boolean comesBack(Plan.Round<Object, Node> round) {
        var taken = new HashSet<Object>();
        for (var step : round.steps()) {
            for (var supply : step.used()) taken.addAll(supply.keySet());
            for (int output : step.process().outputs) if (!loops.contains(output) && taken.contains(output)) return true;
        }
        return false;
    }

    /** What {@code factor} laps do in this step, but with free loops used only as in one. Null if there is no such recipe. */
    private Plan.Step<Object, Node> enlarge(Plan.Step<Object, Node> step, long factor) {
        Node node = step.process();
        BigInteger times = BigInteger.valueOf(factor);
        for (var multiple : node.loopMultiples) if (multiple.factor() == factor) {
            var used = new ArrayList<Map<Object, BigInteger>>();
            for (int port : multiple.ports()) used.add(scaled(step.used().get(port), times));
            return new Plan.Step<>(multiple.recipe(), step.times(), used);
        }
        for (int output : node.outputs) if (loops.contains(output)) return null;
        for (Port port : node.ports) for (int option : port.options) if (loops.contains(option)) return null;
        return new Plan.Step<>(node, step.times().multiply(times), step.used().stream().map(supply -> scaled(supply, times)).toList());
    }

    private Map<Object, BigInteger> scaled(Map<Object, BigInteger> supply, BigInteger times) {
        var result = new LinkedHashMap<Object, BigInteger>();
        supply.forEach((material, amount) -> result.put(material,
            material instanceof Integer id && loops.contains(id) ? amount : amount.multiply(times)));
        return result;
    }

    /** All routes as one set of balances: a column per recipe, and per material where an input accepts several. */
    private final class Mixture {
        final boolean fine;
        final List<Node> recipes = new ArrayList<>();
        final Map<Node, Integer> columns = new IdentityHashMap<>();
        // First of the columns which split a flexible input between its options.
        final Map<Port, Integer> splits = new IdentityHashMap<>();
        final Map<Integer, List<Node>> makers = new HashMap<>();
        final Map<Integer, Integer> rows = new HashMap<>();
        RouteMix solver;
        List<RouteMix.Column> balances;
        double[] limit;
        double[] spare;
        Mending mending;
        // Shares hardly change after that, so there is no use in doing it again.
        boolean mended;
        // Recipes that go round in circles. If they cannot take turns, one of them has to go.
        List<Node> circle;
        // Other recipes to do without, for when the first choice leads nowhere. And the effort when it was made.
        final Deque<BitSet> others = new ArrayDeque<>();
        int retries;
        long choseAt = Long.MAX_VALUE;
        // By how much the whole batches that the mending began with were short.
        Map<Integer, PlannerAmount> lacking;
        int bans;
        int corrections;
        // The last shares, and the last ones free of loops.
        double[] share;
        double[] settled;
        List<Node> sorted;

        Mixture(boolean fine) { this.fine = fine; }
    }

    /**
     * Null when the routes cannot be pooled, for example because the player locked an input to one recipe.
     *
     * <p>With {@code fine}, only the recipes with the smallest yield of each material take part. Whole batches of those
     * leave the least over, which matters if the stock is just enough. It takes more executions, so it comes second.
     */
    private Mixture mixture(boolean fine) {
        mixes++;
        var mix = mixture(fine, null);
        if (mix != null) mix.solver = new RouteMix(mix.limit.length, mix.balances, mix.limit, mix.spare);
        return mix;
    }

    private List<Node> makers(Mixture mix, Port port, int option) {
        var makers = new ArrayList<Node>(2);
        for (Node producer : port.producers()) {
            if (producer.makes(option) > 0 && producer != root && mix.columns.containsKey(producer)) makers.add(producer);
        }
        return makers;
    }

    /** Without a solver, and only with recipes that are {@code near} unless that is null. */
    private Mixture mixture(boolean fine, Set<Node> near) {
        if (rootTimes.bitLength() > MAX_WEIGHED_BITS) return null;
        var mix = new Mixture(fine);
        var ids = new HashSet<Object>();
        var smallest = fine ? smallest() : null;
        boolean dropped = false;
        for (Node node : scanned) {
            if (!node.alive || !node.expanded || node.multiple || near != null && !near.contains(node)) continue;
            if (!ids.add(node.source.id())) return null;
            if (fine && node != root && node.source.yield() > smallest.get(node.output)) {
                dropped = true;
                continue;
            }
            mix.columns.put(node, mix.recipes.size());
            mix.recipes.add(node);
        }
        if (fine && !dropped || mix.recipes.isEmpty() || mix.recipes.get(0) != root) return null;
        var rows = mix.rows;
        int ports = 0;
        int splits = mix.recipes.size();
        for (Node node : mix.recipes) for (Port port : node.ports) {
            if (port.options.length > 1) {
                ports++;
                mix.splits.put(port, splits);
                splits += port.options.length;
            }
            for (int option : port.options) {
                rows.putIfAbsent(option, rows.size());
                var makers = makers(mix, port, option);
                var known = mix.makers.putIfAbsent(option, makers);
                if (known != null && (known.size() != makers.size() || !known.containsAll(makers))) return null;
            }
        }

        double ordered = rootTimes.doubleValue();
        double[] limit = new double[rows.size() + ports];
        double[] spare = new double[limit.length];
        rows.forEach((material, row) -> limit[row] = stocked(initialStock, material).doubleValue() / ordered);
        var columns = new ArrayList<RouteMix.Column>();
        var options = new ArrayList<RouteMix.Column>();
        int next = rows.size();
        for (Node node : mix.recipes) {
            int[] at = new int[node.ports.size() + node.outputs.length];
            double[] amounts = new double[at.length];
            int terms = 0;
            for (int i = 0; i < node.ports.size(); i++) {
                Port port = node.ports.get(i);
                int row = port.options.length == 1 ? rows.get(port.options[0]) : next++;
                double amount = port.source.amount();
                terms = addColumnTerm(at, amounts, terms, row, amount);
                // Rounding may add a batch of any recipe.
                for (int option : port.options) spare[rows.get(option)] += amount / ordered;
                if (port.options.length > 1) for (int option : port.options) {
                    options.add(new RouteMix.Column(new int[]{rows.get(option), row}, new double[]{1, -1}));
                }
            }
            if (node != root) for (int i = 0; i < node.outputs.length; i++) {
                Integer made = rows.get(node.outputs[i]);
                if (made != null) terms = addColumnTerm(at, amounts, terms, made, -node.yields[i]);
            }
            columns.add(compact(at, amounts, terms));
        }
        columns.addAll(options);
        mix.balances = columns;
        mix.limit = limit;
        mix.spare = spare;
        return mix;
    }

    /** The least that any recipe yields, for each material. */
    private Map<Integer, Long> smallest() {
        var result = new HashMap<Integer, Long>();
        for (Node node : scanned) if (node.alive && node.expanded && node != root) result.merge(node.output, node.source.yield(), Math::min);
        return result;
    }

    /** Without the rows that add up to nothing. */
    private static RouteMix.Column compact(int[] rows, double[] amounts, int count) {
        int compact = 0;
        for (int i = 0; i < count; i++) {
            if (amounts[i] == 0.0) continue;
            rows[compact] = rows[i];
            amounts[compact] = amounts[i];
            compact++;
        }
        return new RouteMix.Column(Arrays.copyOf(rows, compact), Arrays.copyOf(amounts, compact));
    }

    private static int addColumnTerm(int[] rows, double[] amounts, int count, int row, double delta) {
        if (delta == 0.0) return count;
        for (int i = 0; i < count; i++) {
            if (rows[i] == row) {
                amounts[i] += delta;
                return count;
            }
        }
        rows[count] = row;
        amounts[count] = delta;
        return count + 1;
    }

    private void blend() {
        Mixture mix = mixture;
        if (mix.mending != null) {
            mend(mix);
            return;
        }
        if (!partial && !weighed && mix.solver.effort() > MAX_FIRST_EFFORT) {
            paused = mix;
            mixture = null;
            return;
        }
        boolean exhausted = mix.solver.effort() > effortLeft;
        // Without the right recipe, the next answer is near. Otherwise it takes long to find out that there is none.
        boolean astray = !mix.others.isEmpty() && mix.retries < MAX_RETRIES && mix.solver.effort() - mix.choseAt > MAX_ASTRAY;
        if (!exhausted && !astray && mix.solver.step()) return;
        double[] share = exhausted || astray ? null : mix.solver.answer();
        if (share == null) {
            if (!exhausted && retry(mix)) return;
            failed(mix);
            if (mix.sorted != null) splitLater(mix, mix.settled, mix.sorted);
            return;
        }
        double ordered = rootTimes.doubleValue();
        for (int i = 0; i < share.length; i++) share[i] *= ordered;

        mix.share = share;
        mix.choseAt = Long.MAX_VALUE;
        // Consumers must come before producers, so walk the routes in use, cancel non-growing cycles
        // directly in the LP flow when possible, and only ban a recipe as a fallback.
        int cancels = 0;
        var sorted = new ArrayList<Node>();
        toposort: while (true) {
            sorted.clear();
            var open = new IdentityHashMap<Node, Boolean>();
            var path = new ArrayDeque<Node>();
            var pending = new ArrayDeque<Deque<Node>>();
            open.put(root, true);
            path.push(root);
            pending.push(suppliers(mix, share, root));
            while (!path.isEmpty()) {
                Node node = pending.peek().poll();
                if (node == null) {
                    pending.pop();
                    open.put(path.peek(), false);
                    sorted.add(path.pop());
                } else if (!open.containsKey(node)) {
                    open.put(node, true);
                    path.push(node);
                    pending.push(suppliers(mix, share, node));
                } else if (open.get(node)) {
                    var cycle = new ArrayList<Node>();
                    for (Node each : path) {
                        cycle.add(each);
                        if (each == node) break;
                    }
                    if (cancels < MAX_CANCELS && cancelCycle(mix, share, cycle)) {
                        cancels++;
                        continue toposort;
                    }
                    if (!mix.mended && !partial && rootTimes.bitLength() < 40) {
                        // It may still work if the recipes take turns. Otherwise do without one of them.
                        long[] runs = new long[share.length];
                        for (int i = 0; i < runs.length; i++) runs[i] = i == mix.columns.get(root) ? capped(rootTimes) : capped(whole(share[i]));
                        mix.circle = cycle;
                        mix.mending = mending(mix, runs);
                    } else ban(mix, cycle);
                    return;
                }
            }
            break;
        }
        Collections.reverse(sorted);
        mix.settled = share;
        mix.sorted = sorted;
        Map<Integer, PlannerAmount> least = null;
        List<Step<K>> nearest = null;
        for (int i = 0; i < MAX_ROUNDINGS; i++) {
            var missing = new HashMap<Integer, PlannerAmount>();
            var result = round(mix, share, sorted, i, rootTimes, missing);
            if (result != null) {
                steps = result;
                found();
                return;
            }
            if (!missing.isEmpty() && (least == null || missing.size() < least.size())) {
                least = missing;
                nearest = attempted;
            }
        }
        mix.lacking = least;
        if (least != null && !partial && !mix.mended && rootTimes.bitLength() < 40) {
            mix.mending = mending(mix, runs(mix, nearest));
            return;
        }
        correct(mix);
    }

    /** Large networks take too long to weigh exactly. But prices also tell roughly how to share the work. */
    private void guess(Mixture mix) {
        if (market == null || rootTimes.bitLength() >= 40) return;
        double[] stock = new double[materials.size()];
        for (int id = 0; id < stock.length; id++) stock[id] = stocked(initialStock, id).doubleValue();
        var trade = new Market(market, rootTimes.doubleValue(), stock);
        if (!trade.plan()) return;
        long[] runs = new long[mix.balances.size()];
        for (int p = 0; p < traded.size(); p++) {
            Node node = traded.get(p);
            Integer column = mix.columns.get(node);
            if (column == null) continue;
            runs[column] = trade.runs(p);
            for (int i = 0; i < node.ports.size(); i++) {
                Port port = node.ports.get(i);
                if (port.options.length > 1) for (int k = 0; k < port.options.length; k++) runs[mix.splits.get(port) + k] = trade.amount(p, i, k);
            }
        }
        mix.mending = mending(mix, runs);
        mixture = mix;
    }

    /** All recipes in use, each after those that make its inputs. Null if they go round in circles. */
    private List<Node> sorted(Mixture mix, double[] share) {
        var result = new ArrayList<Node>();
        var open = new IdentityHashMap<Node, Boolean>();
        var path = new ArrayDeque<Node>();
        var pending = new ArrayDeque<Deque<Node>>();
        open.put(root, true);
        path.push(root);
        pending.push(suppliers(mix, share, root));
        while (!path.isEmpty()) {
            Node next = pending.peek().poll();
            if (next == null) {
                pending.pop();
                open.put(path.peek(), false);
                result.add(path.pop());
            } else if (!open.containsKey(next)) {
                open.put(next, true);
                path.push(next);
                pending.push(suppliers(mix, share, next));
            } else if (open.get(next)) return null;
        }
        return result;
    }

    /** From whole batches that are short of something to others nearby that are not. */
    private Mending mending(Mixture mix, long[] runs) {
        BitSet fixed = mix.solver.banned();
        fixed.set(mix.columns.get(root));
        return new Mending(mix.balances, limits(mix), runs, fixed);
    }

    private long[] runs(Mixture mix, List<Step<K>> near) {
        long[] runs = new long[mix.balances.size()];
        for (var step : near) {
            Node node = nodes.get(step.recipe());
            runs[mix.columns.get(node)] = capped(step.times());
            for (int i = 0; i < node.ports.size(); i++) {
                Port port = node.ports.get(i);
                if (port.options.length > 1) for (int k = 0; k < port.options.length; k++) {
                    runs[mix.splits.get(port) + k] = capped(step.supplies().get(i).getOrDefault(materials.get(port.options[k]), PlannerAmount.ZERO));
                }
            }
        }
        return runs;
    }

    /** Goes on without the least used recipe of a circle. The others are for later. */
    private void ban(Mixture mix, List<Node> circle) {
        var least = new ArrayList<>(circle);
        least.remove(root);
        least.sort(Comparator.comparingDouble(node -> mix.share[mix.columns.get(node)]));
        if (least.isEmpty() || ++mix.bans > MAX_BANS) {
            if (!retry(mix)) failed(mix);
            return;
        }
        for (int i = least.size() - 1; i > 0 && !partial; i--) {
            BitSet without = mix.solver.banned();
            without.set(mix.columns.get(least.get(i)));
            mix.others.push(without);
        }
        mix.solver.ban(mix.columns.get(least.get(0)));
        mix.choseAt = mix.solver.effort();
    }

    /** Back to the last circle and another recipe of it. False if there is none left. */
    private boolean retry(Mixture mix) {
        if (mix.others.isEmpty() || ++mix.retries > MAX_RETRIES) return false;
        mix.bans = 0;
        // Mending does better than that, and there may be many more to try.
        mix.corrections = MAX_CORRECTIONS;
        mix.mended = false;
        mix.solver.banOnly(mix.others.pop());
        mix.choseAt = Long.MAX_VALUE;
        return true;
    }

    private void mend(Mixture mix) {
        for (int i = 0; i < 16; i++) if (mix.mending.effort() > MAX_MENDING || !mix.mending.step()) {
            boolean balanced = mix.mending.done();
            stuck = null;
            var result = balanced ? mended(mix, mix.mending.runs()) : null;
            effortLeft -= mix.mending.effort();
            mix.mending = null;
            if (result == null) {
                // Without any shares this was only a guess.
                if (mix.circle != null) {
                    mix.mended = !balanced;
                    ban(mix, stuck != null ? stuck : mix.circle);
                    mix.circle = null;
                } else if (mix.share == null) mixture = null;
                else {
                    mix.mended = true;
                    correct(mix);
                }
            } else {
                steps = result;
                found();
            }
            return;
        }
    }

    /** The steps in order, or null if there is none. */
    private List<Step<K>> mended(Mixture mix, long[] runs) {
        var sorted = sorted(mix, Arrays.stream(runs).asDoubleStream().toArray());
        if (sorted == null) return takeTurns(mix, runs, null);
        var result = new ArrayList<Step<K>>();
        PlannerAmount[] stock = Arrays.copyOf(initialStock, Math.max(initialStock.length, placed + materials.size()));
        for (Node node : sorted) {
            long times = runs[mix.columns.get(node)];
            var supplies = new ArrayList<Map<K, PlannerAmount>>();
            for (Port port : node.ports) {
                long need = times * port.source.amount();
                var supply = new LinkedHashMap<K, PlannerAmount>(4);
                if (port.options.length == 1) supply.put(materials.get(port.options[0]), PlannerAmount.of(need));
                else for (int k = 0; k < port.options.length && need > 0; k++) {
                    long taken = Math.min(need, runs[mix.splits.get(port) + k]);
                    if (taken > 0) supply.put(materials.get(port.options[k]), PlannerAmount.of(taken));
                    need -= taken;
                }
                for (var used : supply.entrySet()) {
                    int place = place(ids.get(used.getKey()));
                    stock[place] = at(stock, place).subtract(used.getValue());
                    if (stock[place].signum() < 0) return null;
                }
                supplies.add(supply);
            }
            if (node != root) for (int i = 0; i < node.outputs.length; i++) {
                int place = place(node.outputs[i]);
                stock[place] = at(stock, place).add(multiply(PlannerAmount.of(times), node.yields[i]));
            }
            result.add(new Step<>(node.source, PlannerAmount.of(times), supplies));
        }
        return result;
    }

    /** Like {@link #mended}, but what repeats all the time is only written once. */
    private List<Round<K>> scheduled(Mixture mix, long[] runs) {
        if (sorted(mix, Arrays.stream(runs).asDoubleStream().toArray()) == null) {
            var laps = new ArrayList<Round<K>>();
            var last = takeTurns(mix, runs, laps);
            if (last == null) return null;
            if (!last.isEmpty()) laps.add(new Round<>(last, PlannerAmount.ONE));
            return laps;
        }
        var plan = mended(mix, runs);
        return plan == null ? null : List.of(new Round<>(plan, PlannerAmount.ONE));
    }

    private void adopt(List<Round<K>> plan) {
        steps = plan.size() == 1 && plan.get(0).times().equals(PlannerAmount.ONE) ? plan.get(0).steps() : List.of();
        // Within a lap, larger batches are fine as long as they fit into it.
        rounds = !steps.isEmpty() ? null : plan.stream().map(round -> new Round<>(fold(round.steps()), round.times())).toList();
    }

    private static int length(List<? extends Round<?>> plan) { return plan.stream().mapToInt(round -> round.steps().size()).sum(); }

    /**
     * How often what was done since {@code from} can be done again, if it is the same as what came right before. As it
     * went well with what there was, it does again as long as as much is left of everything that gets less.
     */
    private long repeats(Mixture mix, List<Step<K>> result, int before, int from, long[] left, PlannerAmount[] stock) {
        int size = result.size() - from;
        if (size == 0 || from - before != size) return 0;
        for (int i = 0; i < size; i++) {
            var one = result.get(before + i);
            var other = result.get(from + i);
            if (one.recipe() != other.recipe() || !one.times().equals(other.times()) || !one.supplies().equals(other.supplies())) return 0;
        }
        var spent = new HashMap<Integer, Long>();
        var change = new HashMap<Integer, Long>();
        var ran = new HashMap<Integer, Long>();
        for (var step : result.subList(from, result.size())) {
            Node node = nodes.get(step.recipe());
            long times = step.times().longValue();
            ran.merge(mix.columns.get(node), times, Long::sum);
            for (int i = 0; i < node.ports.size(); i++) {
                Port port = node.ports.get(i);
                for (int k = 0; k < port.options.length; k++) {
                    var taken = step.supplies().get(i).get(materials.get(port.options[k]));
                    if (taken == null) continue;
                    if (port.options.length > 1) ran.merge(mix.splits.get(port) + k, taken.longValue(), Long::sum);
                    spent.merge(place(port.options[k]), taken.longValue(), Long::sum);
                    change.merge(place(port.options[k]), -taken.longValue(), Long::sum);
                }
            }
            for (int i = 0; i < node.outputs.length; i++) change.merge(place(node.outputs[i]), Math.multiplyExact(times, node.yields[i]), Long::sum);
        }
        long most = Long.MAX_VALUE;
        for (var each : ran.entrySet()) most = Math.min(most, left[each.getKey()] / each.getValue());
        for (var each : change.entrySet()) if (each.getValue() < 0) {
            most = Math.min(most, (Math.min(1L << 60, capped(at(stock, each.getKey()))) - spent.get(each.getKey())) / -each.getValue());
        }
        if (most <= 0) return 0;
        for (var each : ran.entrySet()) left[each.getKey()] -= each.getValue() * most;
        for (var each : change.entrySet()) {
            stock[each.getKey()] = at(stock, each.getKey()).add(PlannerAmount.of(Math.multiplyExact(each.getValue(), most)));
        }
        return most;
    }

    /**
     * Recipes that go round in circles run a part at a time, as far as there are materials, until all is done. What
     * repeats goes to {@code laps} unless that is null, with everything before it. The rest is returned.
     */
    private List<Step<K>> takeTurns(Mixture mix, long[] runs, List<Round<K>> laps) {
        double[] share = Arrays.stream(runs).asDoubleStream().toArray();
        var open = new ArrayList<Node>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<Node, Boolean>());
        seen.add(root);
        var next = new ArrayDeque<>(seen);
        while (!next.isEmpty()) {
            Node node = next.poll();
            for (Node maker : suppliers(mix, share, node)) if (seen.add(maker)) {
                next.add(maker);
                open.add(maker);
            }
        }
        // Those far from the order come first. The order itself waits for everything else.
        Collections.reverse(open);
        long[] left = runs.clone();
        PlannerAmount[] stock = Arrays.copyOf(initialStock, Math.max(initialStock.length, placed + materials.size()));
        var result = new ArrayList<Step<K>>();
        // Large plans are long even if nothing repeats.
        int longest = laps == null ? MAX_FLAT : MAX_FLAT + 4 * open.size();
        // Where the last passes began.
        var passes = new ArrayList<Integer>();
        while (!open.isEmpty()) {
            boolean moved = false;
            passes.add(result.size());
            for (var all = open.iterator(); all.hasNext(); ) {
                Node node = all.next();
                int column = mix.columns.get(node);
                long times = Math.min(left[column], affordable(mix, node, left, stock));
                if (times == 0) continue;
                if (result.size() == longest || !run(mix, node, times, left, stock, result)) return null;
                moved = true;
                if (left[column] == 0) all.remove();
            }
            if (!moved) {
                stuck = circle(open, left, mix, stock);
                return null;
            }
            if (laps != null) for (int period = 1; period <= MAX_PERIOD && 2 * period <= passes.size(); period++) {
                int from = passes.get(passes.size() - period);
                long again = repeats(mix, result, passes.get(passes.size() - 2 * period), from, left, stock);
                if (again == 0) continue;
                laps.add(new Round<>(List.copyOf(result.subList(0, from)), PlannerAmount.ONE));
                laps.add(new Round<>(List.copyOf(result.subList(from, result.size())), PlannerAmount.of(again + 1)));
                if (length(laps) > longest) return null;
                result.clear();
                passes.clear();
                open.removeIf(node -> left[mix.columns.get(node)] == 0);
                break;
            }
        }
        return (turns = run(mix, root, runs[mix.columns.get(root)], left, stock, result)) ? result : null;
    }

    /** Of recipes that all wait for something, some that wait for each other. Null if something else is the matter. */
    private List<Node> circle(List<Node> waiting, long[] left, Mixture mix, PlannerAmount[] stock) {
        var path = new ArrayList<Node>();
        Node node = waiting.get(0);
        while (node != null && !path.contains(node)) {
            path.add(node);
            Node next = null;
            for (Port port : node.ports) for (int k = 0; k < port.options.length && next == null; k++) {
                if (port.options.length > 1 && left[mix.splits.get(port) + k] == 0
                    || at(stock, place(port.options[k])).compareTo(PlannerAmount.of(port.source.amount())) >= 0) continue;
                for (Node maker : mix.makers.get(port.options[k])) if (left[mix.columns.get(maker)] > 0 && waiting.contains(maker)) next = maker;
            }
            node = next;
        }
        return node == null ? null : path.subList(path.indexOf(node), path.size());
    }

    private long affordable(Mixture mix, Node node, long[] left, PlannerAmount[] stock) {
        long most = Long.MAX_VALUE;
        for (Port port : node.ports) {
            long there = 0;
            for (int k = 0; k < port.options.length; k++) {
                long amount = Math.min(1L << 60, capped(at(stock, place(port.options[k]))));
                there += port.options.length == 1 ? amount : Math.min(amount, left[mix.splits.get(port) + k]);
            }
            // The same may be needed more than once.
            long need = 0;
            for (Port other : node.ports) if (other == port || port.options.length == 1 && Arrays.equals(port.options, other.options)) need += other.source.amount();
            most = Math.min(most, there / need);
        }
        return most;
    }

    /** False if inputs got into each other's way. */
    private boolean run(Mixture mix, Node node, long times, long[] left, PlannerAmount[] stock, List<Step<K>> result) {
        var supplies = new ArrayList<Map<K, PlannerAmount>>();
        for (Port port : node.ports) {
            long need = times * port.source.amount();
            var supply = new LinkedHashMap<K, PlannerAmount>(4);
            for (int k = 0; k < port.options.length && need > 0; k++) {
                int place = place(port.options[k]);
                long taken = Math.min(need, capped(at(stock, place)));
                if (port.options.length > 1) {
                    int split = mix.splits.get(port) + k;
                    taken = Math.min(taken, left[split]);
                    left[split] -= taken;
                }
                if (taken == 0) continue;
                need -= taken;
                stock[place] = at(stock, place).subtract(PlannerAmount.of(taken));
                supply.put(materials.get(port.options[k]), PlannerAmount.of(taken));
            }
            if (need > 0) return false;
            supplies.add(supply);
        }
        if (node != root) for (int i = 0; i < node.outputs.length; i++) {
            int place = place(node.outputs[i]);
            stock[place] = at(stock, place).add(multiply(PlannerAmount.of(times), node.yields[i]));
        }
        left[mix.columns.get(node)] -= times;
        result.add(new Step<>(node.source, PlannerAmount.of(times), supplies));
        return true;
    }

    private void correct(Mixture mix) {
        double ordered = rootTimes.doubleValue();
        var least = mix.lacking;
        if (least != null && mix.corrections++ < MAX_CORRECTIONS) {
            // Whole batches need a little more than the shares said, so plan with that much less.
            least.forEach((material, amount) -> mix.solver.tighten(mix.rows.get(material), amount.doubleValue() / ordered));
            return;
        }
        if (retry(mix)) return;
        failed(mix);
        splitLater(mix, mix.settled, mix.sorted);
    }

    private void failed(Mixture mix) {
        mixture = null;
        effortLeft -= mix.solver.effort();
    }

    private void splitLater(Mixture mix, double[] share, List<Node> sorted) {
        // Shares of all recipes are the better start.
        if (!partial && (split == null || split.mix.fine)) split = new Split(mix, share, sorted);
    }

    /** Most of the order follows the shares. The rest is a small order of its own on what stock remains. */
    private final class Split {
        final Mixture mix;
        final double[] share;
        final List<Node> sorted;
        int next;
        List<Step<K>> bulk;
        BulkPlanner<K> rest;

        Split(Mixture mix, double[] share, List<Node> sorted) {
            this.mix = mix;
            this.share = share;
            this.sorted = sorted;
        }
    }

    private void divide(long deadline) {
        if (split.rest != null) {
            Status answer = split.rest.advance(deadline);
            if (answer == Status.RUNNING) return;
            splitEffort = split.rest.effortLeft;
            if (answer == Status.SUCCESS) {
                steps = join(split.bulk, split.rest.steps());
                found();
            }
            split.rest = null;
            return;
        }
        if (split.next == REMAINDERS.length || splitEffort <= 0) {
            split = null;
            return;
        }
        PlannerAmount left = PlannerAmount.of(REMAINDERS[split.next++]);
        if (left.compareTo(divide(rootTimes, 2)) > 0) return;
        split.bulk = round(split.mix, split.share, split.sorted, split.next - 1, rootTimes.subtract(left), new HashMap<>());
        if (split.bulk == null) return;
        var stock = new HashMap<K, PlannerAmount>();
        for (int id = 0; id < materials.size(); id++) {
            PlannerAmount amount = stocked(initialStock, id);
            if (amount.signum() > 0) stock.put(materials.get(id), amount);
        }
        for (var step : split.bulk) {
            for (var supply : step.supplies()) supply.forEach((material, amount) -> stock.merge(material, amount.negate(), PlannerAmount::add));
            // The finished goods belong to the customer.
            if (step.recipe() == root.source) continue;
            stock.merge(step.recipe().output(), multiply(step.times(), step.recipe().yield()), PlannerAmount::add);
            step.recipe().sides().forEach((side, amount) -> stock.merge(side, multiply(step.times(), amount), PlannerAmount::add));
        }
        split.rest = new BulkPlanner<>(input -> known.getOrDefault(input, List.of()), stock, maxRecipes, root.source, left);
        split.rest.partial = true;
        split.rest.effortLeft = splitEffort;
    }

    // Both plans end with the ordered recipe. Run it once, after the ingredients of both are made.
    private List<Step<K>> join(List<Step<K>> first, List<Step<K>> second) {
        var result = new ArrayList<Step<K>>(first.subList(0, first.size() - 1));
        result.addAll(second.subList(0, second.size() - 1));
        Step<K> a = first.get(first.size() - 1), b = second.get(second.size() - 1);
        var supplies = new ArrayList<Map<K, PlannerAmount>>();
        for (int i = 0; i < a.supplies().size(); i++) {
            var supply = new LinkedHashMap<>(a.supplies().get(i));
            b.supplies().get(i).forEach((material, amount) -> supply.merge(material, amount, PlannerAmount::add));
            supplies.add(supply);
        }
        result.add(new Step<>(a.recipe(), a.times().add(b.times()), supplies));
        return List.copyOf(result);
    }

    /**
     * Cancels a non-growing parasitic cycle (gain <= 1, e.g. 9 ingots <-> 1 block) directly in
     * {@code share} without banning any recipe or re-solving the LP.
     */
    private boolean cancelCycle(Mixture mix, double[] share, List<Node> cycle) {
        int m = cycle.size();
        if (m < 2) return false;
        int[] cols = new int[m];
        Set<Integer> outputs = new HashSet<>(m * 2);
        for (int i = 0; i < m; i++) {
            Node node = cycle.get(i);
            if (node == root || node.outputs.length > 1 || !outputs.add(node.output)) return false;
            int col = mix.columns.get(node);
            if (share[col] < 1e-3) return false;
            cols[i] = col;
        }
        // In cycle = [c_0, c_1, ..., c_{m-1}], c_{(i+1) % m} consumes c_i.output.
        double[] needCoeff = new double[m];
        int[][] splitIndexes = new int[m][];
        double[][] splitCoeffs = new double[m][];
        for (int i = 0; i < m; i++) {
            int outputMat = cycle.get(i).output;
            Node consumer = cycle.get((i + 1) % m);
            double totalCoeff = 0.0;
            int splitCount = 0;
            int[] idxBuf = new int[consumer.ports.size()];
            double[] coeffBuf = new double[consumer.ports.size()];
            for (Port port : consumer.ports) {
                if (port.options.length == 1) {
                    if (port.options[0] == outputMat) totalCoeff += port.source.amount();
                } else {
                    int base = mix.splits.get(port);
                    for (int k = 0; k < port.options.length; k++) {
                        if (port.options[k] == outputMat && share[base + k] >= 1e-3) {
                            totalCoeff += port.source.amount();
                            idxBuf[splitCount] = base + k;
                            coeffBuf[splitCount] = port.source.amount();
                            splitCount++;
                        }
                    }
                }
            }
            if (totalCoeff <= 0.0) return false;
            needCoeff[i] = totalCoeff;
            splitIndexes[i] = Arrays.copyOf(idxBuf, splitCount);
            splitCoeffs[i] = Arrays.copyOf(coeffBuf, splitCount);
        }
        // Compute relative reduction ratios r[0..m-1] so that needCoeff[i] * r[(i+1)%m] == yield[i] * r[i]
        // for i = 0..m-2, and verify gain <= 1 on the closing edge i = m-1.
        double[] ratio = new double[m];
        ratio[0] = 1.0;
        for (int i = 0; i < m - 1; i++) {
            ratio[i + 1] = ratio[i] * cycle.get(i).source.yield() / needCoeff[i];
            if (!Double.isFinite(ratio[i + 1]) || ratio[i + 1] <= 0.0) return false;
        }
        double closingProduction = ratio[m - 1] * cycle.get(m - 1).source.yield();
        if (closingProduction > needCoeff[m - 1] * (1.0 + 1e-9)) return false;

        double scale = Double.POSITIVE_INFINITY;
        for (int i = 0; i < m; i++) {
            scale = Math.min(scale, share[cols[i]] / ratio[i]);
            double consumerRatio = ratio[(i + 1) % m];
            for (int s = 0; s < splitIndexes[i].length; s++) {
                scale = Math.min(scale, share[splitIndexes[i][s]] / (splitCoeffs[i][s] * consumerRatio));
            }
        }
        if (!Double.isFinite(scale) || scale <= 1e-6) return false;

        boolean broke = false;
        for (int i = 0; i < m; i++) {
            double next = share[cols[i]] - scale * ratio[i];
            if (next < 1e-3) {
                next = 0.0;
                broke = true;
            }
            share[cols[i]] = next;
            double consumerRatio = ratio[(i + 1) % m];
            for (int s = 0; s < splitIndexes[i].length; s++) {
                double nextSplit = share[splitIndexes[i][s]] - scale * splitCoeffs[i][s] * consumerRatio;
                if (nextSplit < 1e-3) {
                    nextSplit = 0.0;
                    broke = true;
                }
                share[splitIndexes[i][s]] = nextSplit;
            }
        }
        return broke;
    }

    private Deque<Node> suppliers(Mixture mix, double[] share, Node node) {
        var result = new ArrayDeque<Node>();
        for (Port port : node.ports) {
            for (int i = 0; i < port.options.length; i++) {
                if (port.options.length > 1 && share[mix.splits.get(port) + i] < 1e-3) continue;
                for (Node maker : mix.makers.get(port.options[i])) if (share[mix.columns.get(maker)] >= 1e-3) result.add(maker);
            }
        }
        return result;
    }

    /** Turn shares into whole batches. Every amount is recomputed exactly, so a result is a valid plan. */
    private List<Step<K>> round(Mixture mix, double[] share, List<Node> sorted, int attempt, PlannerAmount wanted,
                                Map<Integer, PlannerAmount> missing) {
        double part = wanted.doubleValue() / rootTimes.doubleValue();
        var demand = new HashMap<Integer, PlannerAmount>();
        var batches = new IdentityHashMap<Node, PlannerAmount>();
        batches.put(root, wanted);
        attempted = null;
        var settled = new HashSet<Integer>();
        var result = new ArrayDeque<Step<K>>();
        for (Node node : sorted) {
            // All consumers of these materials are settled by now, so their totals are final.
            if (node != root) for (int output : node.outputs) if (settled.add(output)) {
                PlannerAmount left = demand.getOrDefault(output, PlannerAmount.ZERO).subtract(stocked(initialStock, output));
                var makers = new ArrayList<Node>();
                for (Node maker : mix.makers.getOrDefault(output, List.of())) {
                    if (share[mix.columns.get(maker)] >= 1e-3) makers.add(maker);
                    // Some may run already for something else they make.
                    left = left.subtract(multiply(batches.getOrDefault(maker, PlannerAmount.ZERO), maker.makes(output)));
                }
                left = PlannerAmount.ZERO.max(left);
                for (Node maker : makers) {
                    PlannerAmount known = batches.getOrDefault(maker, PlannerAmount.ZERO);
                    PlannerAmount more = PlannerAmount.ZERO.max(whole(share[mix.columns.get(maker)] * part).subtract(known))
                        .min(divide(left, maker.makes(output)));
                    batches.put(maker, known.add(more));
                    left = left.subtract(multiply(more, maker.makes(output)));
                }
                int first = pick(attempt, output, makers.size());
                if (!makers.isEmpty() && left.signum() > 0) {
                    Node maker = makers.get(first);
                    // The first one absorbs whatever rounding left over.
                    batches.merge(maker, ceilDiv(left, maker.makes(output)), PlannerAmount::add);
                }
            }
            PlannerAmount times = batches.get(node);
            if (times.isZero()) continue;
            var supplies = new ArrayList<Map<K, PlannerAmount>>(node.ports.size());
            for (Port port : node.ports) {
                PlannerAmount need = multiply(times, port.source.amount());
                Map<K, PlannerAmount> supply = new LinkedHashMap<>(4);
                int count = port.options.length;
                if (count > 1) {
                    int split = mix.splits.get(port);
                    int widest = 0;
                    PlannerAmount left = need;
                    for (int i = 0; i < count; i++) {
                        if (share[split + i] > share[split + widest]) widest = i;
                        PlannerAmount taken = share[split + i] < 1e-3 ? PlannerAmount.ZERO
                            : left.min(whole(share[split + i] * part));
                        if (taken.isZero()) continue;
                        left = left.subtract(taken);
                        supply.put(materials.get(port.options[i]), taken);
                        demand.merge(port.options[i], taken, PlannerAmount::add);
                    }
                    if (left.signum() > 0) {
                        if (attempt == 0) {
                            // Prefer active options that still have unallocated direct stock slack.
                            while (left.signum() > 0) {
                                int best = -1;
                                PlannerAmount bestSlack = PlannerAmount.ZERO;
                                for (int i = 0; i < count; i++) {
                                    if (share[split + i] < 1e-3) continue;
                                    int mat = port.options[i];
                                    PlannerAmount slack = stocked(initialStock, mat)
                                        .subtract(demand.getOrDefault(mat, PlannerAmount.ZERO));
                                    if (slack.compareTo(bestSlack) > 0) {
                                        bestSlack = slack;
                                        best = i;
                                    }
                                }
                                if (best < 0) break;
                                PlannerAmount extra = left.min(bestSlack);
                                left = left.subtract(extra);
                                supply.merge(materials.get(port.options[best]), extra, PlannerAmount::add);
                                demand.merge(port.options[best], extra, PlannerAmount::add);
                            }
                        }
                        if (left.signum() > 0) {
                            int rest = pick(attempt, split, count);
                            if (share[split + rest] < 1e-3) rest = widest;
                            if (share[split + rest] < 1e-3) return null;
                            supply.merge(materials.get(port.options[rest]), left, PlannerAmount::add);
                            demand.merge(port.options[rest], left, PlannerAmount::add);
                        }
                    }
                } else {
                    supply.put(materials.get(port.options[0]), need);
                    demand.merge(port.options[0], need, PlannerAmount::add);
                }
                supplies.add(supply);
            }
            result.push(new Step<>(node.source, times, supplies));
        }
        attempted = List.copyOf(result);
        for (var step : result) if (step.recipe() != root.source) {
            demand.merge(ids.get(step.recipe().output()), multiply(step.times(), step.recipe().yield()).negate(),
                PlannerAmount::add);
            step.recipe().sides().forEach((side, amount) -> demand.merge(ids.get(side), multiply(step.times(), amount).negate(),
                PlannerAmount::add));
        }
        demand.forEach((material, amount) -> {
            PlannerAmount lacking = amount.subtract(stocked(initialStock, material));
            if (lacking.signum() > 0) missing.put(material, lacking);
        });
        return missing.isEmpty() ? attempted : null;
    }

    private static PlannerAmount whole(double share) {
        double floor = Math.floor(share + 1e-3);
        if (!Double.isFinite(floor)) throw new ArithmeticException("Amount too large");
        return floor < 0x1p62 ? PlannerAmount.of((long) floor) : PlannerAmount.of(new BigDecimal(floor).toBigInteger());
    }

    private static int pick(int attempt, int seed, int count) {
        return attempt == 0 || count < 2 ? 0 : (int) Math.floorMod(mix(attempt * 1_000_003L + seed), (long) count);
    }

    /**
     * How much to take from the current source, largest first. Small amounts are all tried. For large ones the
     * useful splits are where something runs out, so those come first and plain fractions follow if they fail.
     */
    private PlannerAmount[] amounts(State now, PlannerAmount most) {
        Task task = now.tasks;
        int options = task.port.options.length;
        long yield = task.source < options ? 1 : task.order.get(task.source - options).yield(task.port);
        PlannerAmount hardMost = most;
        if (task.source < options && rawMaterial != null) {
            int material = task.port.options[task.source];
            if (material < rawMaterial.length && rawMaterial[material]) {
                PlannerAmount reserved = PlannerAmount.ZERO;
                for (Task later = task.next; later != null; later = later.next) {
                    if (later.port != null && later.port.options.length == 1 && later.port.options[0] == material) {
                        reserved = reserved.add(later.need);
                    }
                }
                if (reserved.signum() > 0) {
                    PlannerAmount have = stocked(now.stock, material);
                    if (have.compareTo(reserved) < 0) return new PlannerAmount[0];
                    hardMost = hardMost.min(have.subtract(reserved));
                }
            }
        }
        // The other sources cannot cover more than this, so anything below the difference is hopeless.
        PlannerAmount others = PlannerAmount.ZERO;
        for (int i = task.source + 1; i < options; i++) others = others.add(stocked(now.stock, task.port.options[i]));
        List<Node> producers = task.order == null ? task.port.producers() : task.order;
        for (int i = Math.max(0, task.source - options + 1); i < producers.size() && others.compareTo(task.need) < 0; i++) {
            Node node = producers.get(i);
            if (task.owner.uses(node.source.id())) continue;
            others = others.add(multiply(affordable(node, now.stock, ceilDiv(task.need, node.yield(task.port))), node.yield(task.port)));
        }
        PlannerAmount least = ceilDiv(PlannerAmount.ZERO.max(task.need.subtract(others)), yield);
        if (least.compareTo(hardMost) > 0) return new PlannerAmount[0];
        final PlannerAmount upper = hardMost;
        PlannerAmount range = upper.subtract(least);
        if (range.compareTo(PlannerAmount.of(SMALL_AMOUNT)) <= 0) {
            var all = new PlannerAmount[range.intValue() + 1];
            for (int i = 0; i < all.length; i++) all[i] = upper.subtract(i);
            return all;
        }

        skipped = true;
        var picks = new java.util.TreeSet<PlannerAmount>(Collections.reverseOrder());
        picks.add(upper);
        picks.add(least);
        if (task.source < options) {
            // Leave what later inputs need of this very material.
            int material = task.port.options[task.source];
            PlannerAmount left = stocked(now.stock, material);
            for (Task later = task.next; later != null; later = later.next) {
                if (later.port == null || later.port.options.length != 1 || later.port.options[0] != material) continue;
                left = left.subtract(later.need);
                picks.add(left);
            }
        } else {
            for (Port port : task.order.get(task.source - options).ports) {
                int amount = port.source.amount();
                PlannerAmount left = stocked(port, now.stock);
                picks.add(divide(left, amount));
                for (Task later = task.next; later != null; later = later.next) {
                    if (later.port == null || !overlaps(later.port, port)) continue;
                    left = left.subtract(later.need);
                    if (left.signum() < 0) break;
                    picks.add(divide(left, amount));
                }
            }
        }
        if (detail > 0) for (int part = 2; part <= 6; part++) for (int i = 1; i < part; i++) picks.add(divide(upper.multiply(i), part));
        if (detail > 1) for (var i = upper; i.compareTo(least) > 0; i = i.subtract(PlannerAmount.ONE.max(divide(i, 8)))) picks.add(i);
        return picks.stream().filter(pick -> pick.compareTo(least) >= 0 && pick.compareTo(upper) <= 0)
            .toArray(PlannerAmount[]::new);
    }

    private static boolean overlaps(BulkPlanner<?>.Port a, BulkPlanner<?>.Port b) {
        for (int x : a.options) for (int y : b.options) if (x == y) return true;
        return false;
    }

    private State take(State now, PlannerAmount amount) {
        Task task = now.tasks;
        int options = task.port.options.length;
        if (amount.signum() <= 0) return now.at(task.with(task.need, task.source + 1, task.order));
        if (task.source < options) {
            int material = task.port.options[task.source];
            PlannerAmount[] stock = now.stock.clone();
            int place = places[material];
            long hash = now.stockHash - entry(place, stock[place]);
            stock[place] = stock[place].subtract(amount);
            hash += entry(place, stock[place]);
            Task rest = amount.equals(task.need) ? task.next : task.with(task.need.subtract(amount), task.source + 1, task.order);
            return new State(rest, stock, hash, new Use(task.owner, task.slot, material, amount, now.uses), now.done);
        }
        Node node = task.order.get(task.source - options);
        int serves = node.serves(task.port);
        PlannerAmount made = multiply(amount, node.yields[serves]);
        PlannerAmount used = made.min(task.need);
        Task rest = used.equals(task.need) ? task.next : task.with(task.need.subtract(used), task.source + 1, task.order);
        Use uses = new Use(task.owner, task.slot, node.outputs[serves], used, now.uses);
        return open(new State(rest, now.stock, now.stockHash, uses, now.done), node, amount, task.owner, serves, made.subtract(used));
    }

    /** At most {@code most} batches, or fewer if inputs which cannot be crafted run out. */
    private PlannerAmount affordable(Node node, PlannerAmount[] stock, PlannerAmount most) {
        for (Port port : node.ports) {
            if (port.producers().isEmpty()) most = most.min(divide(stocked(port, stock), port.source.amount()));
        }
        return most;
    }

    private PlannerAmount stocked(Port port, PlannerAmount[] stock) {
        if (port.options.length == 1) return stocked(stock, port.options[0]);
        PlannerAmount total = PlannerAmount.ZERO;
        for (int option : port.options) total = total.add(stocked(stock, option));
        return total;
    }

    private List<Node> rank(Port wanted, PlannerAmount need, PlannerAmount[] stock) {
        List<Node> producers = wanted.producers();
        if (producers.size() < 2) return producers;
        int[] missing = new int[producers.size()];
        for (int i = 0; i < missing.length; i++) {
            Node node = producers.get(i);
            PlannerAmount times = ceilDiv(need, node.yield(wanted));
            for (Port port : node.ports) if (divide(stocked(port, stock), port.source.amount()).compareTo(times) < 0) missing[i]++;
        }
        List<Node> ranked = new ArrayList<>(missing.length);
        for (int count = 0; ranked.size() < missing.length; count++) {
            for (int i = 0; i < missing.length; i++) if (missing[i] == count) ranked.add(producers.get(i));
        }
        return ranked;
    }

    private void finish(State end) {
        Map<Fire, List<Map<K, PlannerAmount>>> supplies = new IdentityHashMap<>();
        var fires = new ArrayDeque<Fire>();
        for (Done done = end.done; done != null; done = done.next) {
            fires.push(done.fire);
            var slots = new ArrayList<Map<K, PlannerAmount>>();
            for (int i = 0; i < done.fire.node.ports.size(); i++) slots.add(new LinkedHashMap<>());
            supplies.put(done.fire, slots);
        }
        for (Use use = end.uses; use != null; use = use.next) {
            supplies.get(use.owner).get(use.slot).merge(materials.get(use.material), use.amount, PlannerAmount::add);
        }
        var result = new ArrayList<Step<K>>();
        for (Fire fire : fires) result.add(new Step<>(fire.node.source, fire.times, supplies.get(fire)));
        steps = List.copyOf(result);
        found();
        choices.clear();
        seen.clear();
        previousSeen.clear();
    }
}
