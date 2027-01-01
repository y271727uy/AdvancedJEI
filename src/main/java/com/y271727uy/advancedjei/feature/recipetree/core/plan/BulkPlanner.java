package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.computatio.api.dispensatio.Dispensatio;
import com.y271727uy.computatio.api.dispensatio.Limits;
import com.y271727uy.computatio.api.dispensatio.Plan;
import com.y271727uy.computatio.api.dispensatio.Solver;
import com.y271727uy.computatio.api.implicatio.Implicatio;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2ObjectLinkedOpenHashMap;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    /** Recipes with an equal {@code id} never nest inside each other. */
    public record Recipe<K>(Object id, K output, long yield, List<Input<K>> inputs) {}

    /** Producers in order of preference. Repeated calls should return the same recipe instances. */
    public interface Book<K> {
        List<Recipe<K>> producing(Input<K> input);
    }

    /** Steps are in a valid execution order. {@code supplies} holds the materials used for each input. */
    public record Step<K>(Recipe<K> recipe, PlannerAmount times, List<Map<K, PlannerAmount>> supplies) {}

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
    private static final int MAX_CORRECTIONS = 12;
    // About 20 seconds of weighing routes, which only networks of many thousand patterns get near.
    private static final long MAX_EFFORT = 400_000_000L;
    private static final long MAX_SPLIT_EFFORT = 60_000_000L;
    private static final int MAX_ROUNDINGS = 24;
    // Looking for a proof that materials are missing takes a few milliseconds, or long if numbers have many digits.
    private static final Limits PROOF_LIMITS = new Limits(20_000_000L, 0);
    private static final int MAX_PROOF_BITS = 128;
    // Longer plans are loops which run many times. GrowthLoops handles those.
    private static final int MAX_SPARE_STEPS = 256;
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

        Port(Input<K> source) {
            this.source = source;
            options = source.options().size() == 1 ? new int[]{idOf(source.options().get(0))}
                : source.options().stream().distinct().mapToInt(BulkPlanner.this::idOf).toArray();
        }

        List<Node> producers() {
            if (producers == null) {
                producers = new ArrayList<>();
                if (detached) {
                    // Too far away to have been looked up in time.
                    incomplete = true;
                    return producers;
                }
                List<Recipe<K>> found = book.producing(source);
                known.put(source, found);
                for (Recipe<K> recipe : found) {
                    Node node = nodeOf(recipe);
                    if (!producers.contains(node)) producers.add(node);
                }
            }
            return producers;
        }
    }

    private final class Node {
        final Recipe<K> source;
        final int output;
        final long code = mix(nodes.size() + 1);
        final List<Port> ports;
        // Inputs with fewer alternatives last, as the tasks for them are stacked.
        final int[] slots;
        // Whether the initial stock rules this recipe out, once the direct pass has asked.
        Boolean hopeless;
        boolean alive = true;
        boolean expanded;
        boolean rejected;
        // Valid for the direct pass numbered seenBy.
        int seenBy;
        boolean open;
        PlannerAmount demand = PlannerAmount.ZERO;

        Node(Recipe<K> source) {
            this.source = source;
            output = idOf(source.output());
            ports = new ArrayList<>(source.inputs().size());
            for (Input<K> input : source.inputs()) ports.add(new Port(input));
            slots = IntStream.range(0, ports.size()).boxed()
                .sorted(Comparator.comparingInt(slot -> -ports.get(slot).options.length)).mapToInt(Integer::intValue).toArray();
        }
    }

    /** One batch of a recipe. The parent chain is what prevents a recipe from feeding itself. */
    private final class Fire {
        final Node node;
        final PlannerAmount times;
        final Fire parent;
        final int depth;
        final long hash;

        Fire(Node node, PlannerAmount times, Fire parent) {
            this.node = node;
            this.times = times;
            this.parent = parent;
            depth = parent == null ? 0 : parent.depth + 1;
            hash = mix((parent == null ? 0 : parent.hash) + node.code);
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
    private int mixes;
    private long effortLeft = MAX_EFFORT;
    private long splitEffort = MAX_SPLIT_EFFORT;
    private boolean mixing;
    private Split split;
    private Solver<Object, Node> proof;
    private boolean proofTried;
    // A plan which turned up instead of a proof. It ignores which recipes are preferred, so it only serves in need.
    private List<Step<K>> spare;
    // Set for the planner which handles such a remainder.
    private boolean partial;
    private boolean incomplete;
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
    public boolean makeshift() { return status == Status.SUCCESS && steps == spare; }

    /** Execution order, producers first and the ordered recipe last. Empty unless successful. */
    public List<Step<K>> steps() { return steps; }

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
            // See MAX_BITS.
            steps = List.of();
            return status = Status.LIMIT;
        }
    }

    private Status run(long deadline, boolean prepareOnly) {
        if (start == null) state = start = open(new State(null, initialStock, 0, null, null), root, rootTimes, null, PlannerAmount.ZERO);
        while (status == Status.RUNNING && !(prepareOnly && mixing)) {
            if (directActive && (detached || !prepareOnly || ticks < PREPARED_STEPS)) direct();
            else if (!pruned) scan();
            else if (mixing) {
                mixing = false;
                mixture = mixture();
            } else if (split != null) divide(deadline);
            else if (mixture != null) blend();
            else if (mixes > 0 && !partial && !proofTried) prove();
            else if (++work > (partial ? MAX_WORK[0] : MAX_WORK[detail])) refine();
            else search();
            if (directActive && (++ticks & 3) != 0 && (detached || ticks < PREPARED_STEPS)) continue;
            if ((work & 15) == 0 && System.nanoTime() - deadline >= 0) break;
        }
        return status;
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

    private static long mix(long value) {
        value = (value + 0x9E3779B97F4A7C15L ^ value >>> 30) * 0xBF58476D1CE4E5B9L;
        value = (value ^ value >>> 27) * 0x94D049BB133111EBL;
        return value ^ value >>> 31;
    }

    // Order-independent, so changing one entry updates the ledger's fingerprint in place.
    private static long entry(int place, PlannerAmount amount) {
        return amount.isZero() ? 0 : mix(mix(place + 1) + print(amount));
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
        visited++;
        visits.push(new Visit(node));
    }

    /** Returns the recipe that ran short, or null after publishing a complete plan. */
    private Node settle() {
        PlannerAmount[] stock = initialStock.clone();
        var result = new ArrayDeque<Step<K>>();
        for (int i = order.size() - 1; i >= 0; i--) {
            Node node = order.get(i);
            PlannerAmount times = node == root ? rootTimes : ceilDiv(node.demand, node.source.yield());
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
                    producer.demand = producer.demand.add(need);
                    supply.merge(producer.source.output(), need, PlannerAmount::add);
                }
                supplies.add(supply);
            }
            result.push(new Step<>(node.source, times, supplies));
        }
        steps = List.copyOf(result);
        status = Status.SUCCESS;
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
        var starts = new ArrayList<Object>(toScan);
        toScan.clear();
        for (int id = 0; id < materials.size(); id++) if (stocked(initialStock, id).signum() > 0) starts.add(id);
        // An input may name its producers itself, so they count as things to have, like the materials in stock.
        var routes = Implicatio.<Object, Node>builder();
        for (Node each : scanned) {
            if (unknown.contains(each)) continue;
            var inputs = new ArrayList<List<Object>>(each.ports.size());
            for (Port port : each.ports) {
                var options = new ArrayList<Object>(port.producers());
                for (int option : port.options) options.add(option);
                inputs.add(options);
            }
            routes.edge(each, inputs, List.of(each));
        }
        var reach = routes.build().reach(starts);
        for (Node each : scanned) each.alive = reach.contains(each);
        if (!scanned.get(0).alive) status = Status.MISSING;
        for (Node each : scanned) if (!unknown.contains(each)) {
            each.expanded = true;
            for (Port port : each.ports) port.producers().removeIf(producer -> !producer.alive);
        }
        if (unknown.isEmpty()) {
            boolean[] produced = new boolean[materials.size()];
            for (Node each : scanned) {
                if (each.alive && each != root && each.output < produced.length) produced[each.output] = true;
            }
            rawMaterial = new boolean[materials.size()];
            for (int id = 0; id < rawMaterial.length; id++) rawMaterial[id] = !produced[id];
        }
        pruned = true;
    }

    private State open(State from, Node node, PlannerAmount times, Fire parent, PlannerAmount surplus) {
        Fire fire = new Fire(node, times, parent);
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
                if (skipped || incomplete && mixes == 0) refine();
                else if (incomplete) giveUp();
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
            if (task.need.signum() > 0) {
                int output = place(task.owner.node.output);
                stock = Arrays.copyOf(stock, Math.max(stock.length, output + 1));
                hash -= entry(output, at(stock, output));
                stock[output] = at(stock, output).add(task.need);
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
                : affordable(node, now.stock, ceilDiv(task.need, node.source.yield()));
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
        if (proof == null) proof = shortage();
        if (proof != null && !proof.hasPlan() && proof.step()) return;
        if (proof != null && proof.hasPlan()) spare = adopt(proof.plan());
        else if (proof != null && proof.status() == Solver.Status.IMPOSSIBLE) status = Status.MISSING;
        proof = null;
        proofTried = true;
    }

    private void giveUp() {
        if (spare != null) steps = spare;
        status = spare != null ? Status.SUCCESS : Status.LIMIT;
    }

    /** The plan as steps, or null if it is too long or does something this planner must not do. */
    private List<Step<K>> adopt(Plan<Object, Node> plan) {
        var makers = new HashMap<Object, Set<Node>>();
        long length = 0;
        for (var round : plan.rounds()) {
            if (round.times().bitLength() > 16) return null;
            length += round.times().longValue() * round.steps().size();
            if (length > MAX_SPARE_STEPS) return null;
            for (var step : round.steps()) makers.computeIfAbsent(step.process().output, key -> new HashSet<>()).add(step.process());
        }
        var result = new ArrayList<Step<K>>();
        PlannerAmount[] stock = Arrays.copyOf(initialStock, Math.max(initialStock.length, placed + materials.size()));
        var order = new ArrayList<Map<K, PlannerAmount>>();
        for (Port ignored : root.ports) order.add(new LinkedHashMap<>());
        for (var round : plan.rounds()) for (long lap = round.times().longValue(); lap > 0; lap--) for (var step : round.steps()) {
            Node node = step.process();
            PlannerAmount times = PlannerAmount.of(step.times());
            var supplies = new ArrayList<Map<K, PlannerAmount>>();
            for (int i = 0; i < node.ports.size(); i++) {
                Port port = node.ports.get(i);
                Map<K, PlannerAmount> supply = node == root ? order.get(i) : new LinkedHashMap<>();
                for (var used : step.used().get(i).entrySet()) {
                    int material = (Integer) used.getKey();
                    // The player may have ruled out some of the recipes for this input.
                    if (Arrays.stream(port.options).noneMatch(option -> option == material)
                        || !port.producers().containsAll(makers.getOrDefault(material, Set.of()))) return null;
                    PlannerAmount amount = PlannerAmount.of(used.getValue());
                    supply.merge(materials.get(material), amount, PlannerAmount::add);
                    int place = place(material);
                    stock[place] = at(stock, place).subtract(amount);
                    if (stock[place].signum() < 0) return null;
                }
                supplies.add(supply);
            }
            // The order runs once, at the end. Its product belongs to the customer, so it is not there for others.
            if (node == root) continue;
            int place = place(node.output);
            stock[place] = at(stock, place).add(multiply(times, node.source.yield()));
            result.add(new Step<>(node.source, times, supplies));
        }
        result.add(new Step<>(root.source, rootTimes, order));
        return List.copyOf(result);
    }

    /** Null if there is no point in trying. */
    private Solver<Object, Node> shortage() {
        if (rootTimes.bitLength() > MAX_PROOF_BITS) return null;
        // Recipes which were not looked up could make up for anything.
        for (Node node : scanned) if (node.alive && !node.expanded) return null;
        var problem = Dispensatio.<Object, Node>problem();
        for (int id = 0; id < materials.size(); id++) {
            PlannerAmount amount = stocked(initialStock, id);
            if (amount.signum() > 0) problem.stock(id, amount.toBigInteger());
        }
        problem.demand(root, rootTimes.toBigInteger());
        for (Node node : scanned) if (node.alive) {
            var process = problem.process(node, 1);
            for (Port port : node.ports) {
                var options = new HashSet<Object>();
                for (int option : port.options) options.add(option);
                for (Node producer : port.producers()) options.add(producer.output);
                process.input(port.source.amount(), options);
            }
            // The order itself counts apart from its product, which others may need as well.
            if (node == root) process.output(root, 1);
            process.output(node.output, node.source.yield()).add();
        }
        return problem.build().solver(PROOF_LIMITS);
    }

    /** All routes as one set of balances: a column per recipe, and per material where an input accepts several. */
    private final class Mixture {
        final List<Node> recipes = new ArrayList<>();
        final Map<Node, Integer> columns = new IdentityHashMap<>();
        // First of the columns which split a flexible input between its options.
        final Map<Port, Integer> splits = new IdentityHashMap<>();
        final Map<Integer, List<Node>> makers = new HashMap<>();
        final Map<Integer, Integer> rows = new HashMap<>();
        RouteMix solver;
        int bans;
        int corrections;
        // The last shares free of loops.
        double[] share;
        List<Node> sorted;
    }

    /** Null when the routes cannot be pooled, for example because the player locked an input to one recipe. */
    private Mixture mixture() {
        mixes++;
        if (rootTimes.bitLength() > MAX_WEIGHED_BITS) return null;
        var mix = new Mixture();
        var ids = new HashSet<Object>();
        for (Node node : scanned) {
            if (!node.alive || !node.expanded) continue;
            if (!ids.add(node.source.id())) return null;
            mix.columns.put(node, mix.recipes.size());
            mix.recipes.add(node);
        }
        if (mix.recipes.isEmpty() || mix.recipes.get(0) != root) return null;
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
                var makers = new ArrayList<Node>();
                for (Node producer : port.producers()) {
                    if (producer.output == option && producer != root && mix.columns.containsKey(producer)) makers.add(producer);
                }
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
            int[] at = new int[node.ports.size() + 1];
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
            Integer made = rows.get(node.output);
            if (made != null && node != root) {
                terms = addColumnTerm(at, amounts, terms, made, -node.source.yield());
            }
            int compact = 0;
            for (int i = 0; i < terms; i++) {
                if (amounts[i] == 0.0) continue;
                at[compact] = at[i];
                amounts[compact] = amounts[i];
                compact++;
            }
            columns.add(new RouteMix.Column(Arrays.copyOf(at, compact), Arrays.copyOf(amounts, compact)));
        }
        columns.addAll(options);
        mix.solver = new RouteMix(limit.length, columns, limit, spare);
        return mix;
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
        boolean exhausted = mix.solver.effort() > effortLeft;
        if (!exhausted && mix.solver.step()) return;
        double[] share = exhausted ? null : mix.solver.answer();
        if (share == null) {
            mixture = null;
            effortLeft -= mix.solver.effort();
            if (!partial && mix.share != null) split = new Split(mix, mix.share, mix.sorted);
            return;
        }
        double ordered = rootTimes.doubleValue();
        for (int i = 0; i < share.length; i++) share[i] *= ordered;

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
                    Node weakest = node;
                    for (Node each : cycle) {
                        if (each != root && share[mix.columns.get(each)] < share[mix.columns.get(weakest)]) weakest = each;
                    }
                    if (weakest == root || ++mix.bans > MAX_BANS) mixture = null;
                    else mix.solver.ban(mix.columns.get(weakest));
                    return;
                }
            }
            break;
        }
        Collections.reverse(sorted);
        mix.share = share;
        mix.sorted = sorted;
        Map<Integer, PlannerAmount> least = null;
        for (int i = 0; i < MAX_ROUNDINGS; i++) {
            var missing = new HashMap<Integer, PlannerAmount>();
            var result = round(mix, share, sorted, i, rootTimes, missing);
            if (result != null) {
                steps = result;
                status = Status.SUCCESS;
                return;
            }
            if (!missing.isEmpty() && (least == null || missing.size() < least.size())) least = missing;
        }
        if (least != null && mix.corrections++ < MAX_CORRECTIONS) {
            // Whole batches need a little more than the shares said, so plan with that much less.
            least.forEach((material, amount) -> mix.solver.tighten(mix.rows.get(material), amount.doubleValue() / ordered));
            return;
        }
        mixture = null;
        effortLeft -= mix.solver.effort();
        if (!partial) split = new Split(mix, share, sorted);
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
                steps = join(split.bulk, split.rest.steps);
                status = Status.SUCCESS;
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
            if (step.recipe() != root.source) stock.merge(step.recipe().output(), multiply(step.times(), step.recipe().yield()), PlannerAmount::add);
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
            if (node == root || !outputs.add(node.output)) return false;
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
        var result = new ArrayDeque<Step<K>>();
        for (Node node : sorted) {
            // All consumers of this material are settled by now, so its total is final.
            if (!batches.containsKey(node)) {
                PlannerAmount left = PlannerAmount.ZERO.max(demand.getOrDefault(node.output, PlannerAmount.ZERO)
                    .subtract(stocked(initialStock, node.output)));
                var makers = new ArrayList<Node>();
                for (Node maker : mix.makers.get(node.output)) if (share[mix.columns.get(maker)] >= 1e-3) makers.add(maker);
                for (Node maker : makers) {
                    PlannerAmount times = whole(share[mix.columns.get(maker)] * part).min(divide(left, maker.source.yield()));
                    batches.put(maker, times);
                    left = left.subtract(multiply(times, maker.source.yield()));
                }
                int first = pick(attempt, node.output, makers.size());
                for (int i = 0; i < makers.size() && left.signum() > 0; i++) {
                    Node maker = makers.get((first + i) % makers.size());
                    // The first one absorbs whatever rounding left over.
                    PlannerAmount times = ceilDiv(left, maker.source.yield());
                    batches.merge(maker, times, PlannerAmount::add);
                    left = PlannerAmount.ZERO;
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
        for (var step : result) if (step.recipe() != root.source) {
            demand.merge(ids.get(step.recipe().output()), multiply(step.times(), step.recipe().yield()).negate(),
                PlannerAmount::add);
        }
        demand.forEach((material, amount) -> {
            PlannerAmount lacking = amount.subtract(stocked(initialStock, material));
            if (lacking.signum() > 0) missing.put(material, lacking);
        });
        return missing.isEmpty() ? List.copyOf(result) : null;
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
        long yield = task.source < options ? 1 : task.order.get(task.source - options).source.yield();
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
            others = others.add(multiply(affordable(node, now.stock, ceilDiv(task.need, node.source.yield())), node.source.yield()));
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
        PlannerAmount made = multiply(amount, node.source.yield());
        PlannerAmount used = made.min(task.need);
        Task rest = used.equals(task.need) ? task.next : task.with(task.need.subtract(used), task.source + 1, task.order);
        Use uses = new Use(task.owner, task.slot, node.output, used, now.uses);
        return open(new State(rest, now.stock, now.stockHash, uses, now.done), node, amount, task.owner, made.subtract(used));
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
            PlannerAmount times = ceilDiv(need, node.source.yield());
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
        status = Status.SUCCESS;
        choices.clear();
        seen.clear();
        previousSeen.clear();
    }
}
