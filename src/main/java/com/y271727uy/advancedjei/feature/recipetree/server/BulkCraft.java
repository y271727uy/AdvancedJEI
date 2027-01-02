package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.feature.recipetree.core.util.ToolWear;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.GrowthLoops;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.LoopOrder;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.computatio.api.math.SafeMath;
import it.unimi.dsi.fastutil.objects.Reference2ObjectLinkedOpenHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.Predicate;

// Translates recipes, tags and tree hints for BulkPlanner, then unrolls its answer into single crafts.
// Tools are counted by the crafts they are good for, and what is left of other ingredients, such as an empty bucket, is
// a side product. Recipes with custom logic are left to the
// backtracking planner.
final class BulkCraft {
    interface Assembler {
        CraftPlanner.Operation assemble(Recipe<?> recipe, List<ItemStack> inputs, boolean target);
    }

    private static final int MAX_OPERATIONS = 32768;
    // Uses of a tool made for the order. More crafts than any inventory has materials for, yet small enough to calculate with.
    private static final long MAX_USES = 1L << 44;
    // One slot of the player's inventory stays free.
    private static final int MAX_SLOTS = 35;
    private static final int MAX_STEPS = 2048;
    // Equal crafts are merged, so a short list of steps alone does not bound the work.
    private static final int MAX_PORTIONS = 32768;
    private static final CraftNetwork.Hint AUTO = new CraftNetwork.Hint(-1, -1, false);

    // One distinct item and tag, or for tools their remaining uses whatever their wear. Compared by identity.
    private static final class Kind {
        final ItemStack stack;
        final ToolWear wear;
        // Tools which were ordered are goods, not to be used.
        final boolean goods;
        final long slot;
        final List<Batch> makers = new ArrayList<>();
        // Loops which need some of it in stock until they are done.
        final List<Batch> loops = new ArrayList<>();
        long held;
        // While planning the order of crafts: includes what is set aside but not used yet.
        long present;
        int stockedOrder = -1;
        // What one of it leaves in the grid. See leaves().
        boolean asked;
        Kind left;
        int leftCount;

        Kind(ItemStack stack, ToolWear wear, boolean goods) {
            this.stack = stack.copyWithCount(1);
            this.wear = wear;
            this.goods = goods;
            long uses = wear == null ? 1 : wear.uses(ToolWear.fresh(stack));
            slot = uses == ToolWear.ENDLESS ? uses : uses * stack.getMaxStackSize();
        }

        boolean is(ItemStack other) {
            return wear == null ? ItemStack.isSameItemSameTags(stack, other) : ToolWear.same(stack, other);
        }

        long amount(ItemStack item) {
            if (wear == null) return item.getCount();
            long uses = wear.uses(item);
            return uses == ToolWear.ENDLESS ? uses : uses * item.getCount();
        }
    }

    private record Route(Recipe<?> recipe, int node) {}
    private record Group(List<Kind> options, CraftNetwork.Hint hint, List<Route> routes) {}
    // slots[i] is the input group used by the recipe's i-th non-empty ingredient.
    private record Source(Recipe<?> recipe, int[] slots) {}

    // The same craft several times in a row.
    private static final class Run {
        final CraftPlanner.Operation craft;
        final Map<Kind, Integer> inputs = new LinkedHashMap<>();
        final PlannerAmount times;
        PlannerAmount left;

        Run(CraftPlanner.Operation craft, Kind[] inputs, PlannerAmount times) {
            this.craft = craft;
            this.times = times;
            for (Kind kind : inputs) this.inputs.merge(kind, 1, Integer::sum);
        }
    }

    private static final class Batch {
        final List<Run> crafts = new ArrayList<>();
        final Kind output;
        final long yield;
        final Map<Kind, Long> sides;
        final PlannerAmount times;
        // Only for loops: one batch per recipe.
        final GrowthLoops.Lap<Kind> lap;
        final List<Batch> parts = new ArrayList<>();
        int current;
        PlannerAmount left;
        boolean active;

        Batch(BulkPlanner.Step<Kind> step, GrowthLoops.Lap<Kind> lap) {
            output = step.recipe().output();
            yield = step.recipe().yield();
            sides = step.recipe().sides();
            times = step.times();
            this.lap = lap;
        }

        void reset() {
            left = times;
            current = 0;
            active = false;
            for (Run run : crafts) run.left = run.times;
            parts.forEach(Batch::reset);
        }
    }

    private final CraftNetwork.Request request;
    private final ServerRecipeIndex index;
    private final ServerLevel level;
    private final Predicate<Recipe<?>> supported;
    private final Predicate<Recipe<?>> bulkSupported;
    private final Function<Recipe<?>, List<Ingredient>> recipeIngredients;
    private final boolean supportsTools;
    // Tree nodes whose branch holds a choice locked by the player. The others only say which recipe is preferred,
    // so equal recipes can share one node.
    private final BitSet locked = new BitSet();
    private final Set<net.minecraft.resources.ResourceLocation> preferred = new HashSet<>();
    private final Map<Item, List<Kind>> kinds = new IdentityHashMap<>();
    private final List<Kind> stocked = new ArrayList<>();
    private final Map<Item, List<Kind>> stockedByItem = new IdentityHashMap<>();
    private final Map<Object, Optional<BulkPlanner.Recipe<Kind>>> recipes = new HashMap<>();
    private BulkPlanner<Kind> planner;
    private BulkPlanner.Recipe<Kind> root;
    // The ordered recipe as a loop if it needs its own output. The order then counts what is gained.
    private GrowthLoops.Lap<Kind> rootLap;
    private Map<Kind, Long> amounts;
    private final Map<BulkPlanner.Recipe<Kind>, GrowthLoops.Lap<Kind>> laps = new IdentityHashMap<>();

    // Difficult orders finish here, so they neither wait for the next tick nor slow it down. Recipes and
    // ingredients may run code of other mods and are therefore only touched on the server thread.
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
        new LinkedBlockingQueue<>(), task -> {
            var thread = new Thread(task, "AdvancedJEI crafting planner");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        });
    static { WORKERS.allowCoreThreadTimeOut(true); }

    private static final long WORKER_SLICE_NANOS = 5_000_000L;
    // Orders this small are checked for loops right away.
    private static final int MAX_QUICK_LOOKUPS = 256;
    private GrowthLoops<Kind> loops;
    // Every answer of the recipe book to the first planner.
    private Map<BulkPlanner.Input<Kind>, List<BulkPlanner.Recipe<Kind>>> known;
    // Replaces the plan if only all of it at once works out.
    private List<BulkPlanner.Step<Kind>> whole;
    private Future<BulkPlanner.Status> pending;
    private volatile boolean cancelled;
    // Whether something was left out that the backtracking planner could still use.
    private boolean omitted;
    // What the ingredients looked at so far accept.
    private final List<Predicate<Kind>> wanted = new ArrayList<>();

    private BulkCraft(CraftNetwork.Request request, ServerRecipeIndex index, ServerLevel level,
                      Predicate<Recipe<?>> supported, Predicate<Recipe<?>> bulkSupported,
                      Function<Recipe<?>, List<Ingredient>> recipeIngredients, boolean supportsTools) {
        this.request = request;
        this.index = index;
        this.level = level;
        this.supported = supported;
        this.bulkSupported = bulkSupported;
        this.recipeIngredients = recipeIngredients;
        this.supportsTools = supportsTools;
        for (int i = 0; i < request.nodes().size(); i++) {
            var node = request.nodes().get(i);
            preferred.add(node.recipe());
            for (var hint : node.inputs()) {
                if (hint.fixed() || hint.item() >= 0 || hint.producer() >= 0 && hint.producer() < i && locked.get(hint.producer())) locked.set(i);
            }
        }
    }

    static BulkCraft create(CraftNetwork.Request request, List<ItemStack> stock, ServerRecipeIndex index,
                            ServerLevel level, Predicate<Recipe<?>> supported, Predicate<Recipe<?>> bulkSupported,
                            Function<Recipe<?>, List<Ingredient>> recipeIngredients, boolean supportsTools) {
        var craft = new BulkCraft(request, index, level, supported, bulkSupported, recipeIngredients, supportsTools);
        for (ItemStack item : stock) {
            Kind kind = craft.kind(item);
            if (kind.held == 0) craft.stocked.add(kind);
            kind.held = Math.min(ToolWear.ENDLESS, kind.held + kind.amount(item));
        }
        craft.stocked.sort(Comparator.comparing(kind -> kind.stack.hasTag()));
        for (int i = 0; i < craft.stocked.size(); i++) {
            Kind kind = craft.stocked.get(i);
            kind.stockedOrder = i;
            craft.stockedByItem.computeIfAbsent(kind.stack.getItem(), ignored -> new ArrayList<>(1)).add(kind);
        }
        int node = request.nodes().size() - 1;
        var recipe = level.getRecipeManager().byKey(request.nodes().get(node).recipe()).orElse(null);
        var root = craft.root(new Route(recipe, craft.locked.get(node) ? node : -1));
        if (root == null) return null;
        var amounts = new LinkedHashMap<Kind, Long>();
        for (Kind kind : craft.stocked) amounts.put(kind, (long) kind.held);
        craft.root = root;
        craft.amounts = amounts;
        craft.rootLap = GrowthLoops.self(root, amounts);
        if (craft.rootLap != null) craft.laps.put(craft.rootLap.recipe(), craft.rootLap);
        craft.planner = craft.planner(craft::producing);
        return craft;
    }

    private BulkPlanner.Recipe<Kind> target() { return rootLap == null ? root : rootLap.recipe(); }

    private BulkPlanner<Kind> planner(BulkPlanner.Book<Kind> book) { return planner(book, amounts, target(), request.target().ceilDiv(PlannerAmount.of(target().yield()))); }

    private BulkPlanner<Kind> planner(BulkPlanner.Book<Kind> book, Map<Kind, Long> stock, BulkPlanner.Recipe<Kind> target, PlannerAmount times) {
        var picky = new BulkPlanner.Book<Kind>() {
            @Override
            public List<BulkPlanner.Recipe<Kind>> producing(BulkPlanner.Input<Kind> input) { return book.producing(input); }

            @Override
            public boolean picked(BulkPlanner.Recipe<Kind> recipe) { return recipe.id() instanceof net.minecraft.resources.ResourceLocation id && preferred.contains(id); }
        };
        return new BulkPlanner<>(picky, stock, target, times);
    }

    /** Easy orders are answered at once. The others move to a worker when the time is up. */
    BulkPlanner.Status advance(long deadline) {
        if (pending == null) {
            if (!planner.prepare(deadline)) return BulkPlanner.Status.RUNNING;
            if (planner.status() == BulkPlanner.Status.SUCCESS) return BulkPlanner.Status.SUCCESS;
            if (planner.status() != BulkPlanner.Status.RUNNING && planner.known().size() <= MAX_QUICK_LOOKUPS) {
                if (!findLoops()) return planner.status();
            }
            pending = WORKERS.submit(this::finish);
            return BulkPlanner.Status.RUNNING;
        }
        if (!pending.isDone()) return BulkPlanner.Status.RUNNING;
        try {
            return pending.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return BulkPlanner.Status.RUNNING;
        } catch (ExecutionException error) {
            throw new IllegalStateException("Crafting planner failed", error.getCause());
        }
    }

    private BulkPlanner.Status finish() throws InterruptedException {
        var status = search();
        if (cancelled || status == BulkPlanner.Status.SUCCESS && !planner.makeshift()) return status;
        // Loops can be costly to solve, so only if nothing else works.
        if (loops == null && !findLoops()) return status;
        if (!loops.find(this::check)) return start(status);
        laps.putAll(loops.laps());
        var first = planner;
        var firstLap = rootLap;
        if (rootLap == null) rootLap = loops.rootLap();
        planner = planner(loops::producing);
        var second = search();
        if (second == BulkPlanner.Status.SUCCESS && !(status == second && planner.makeshift())) return second;
        // No other planner knows loops, so the first answer still holds if this one fails.
        planner = first;
        rootLap = firstLap;
        return start(status);
    }

    private void check() throws InterruptedException {
        if (cancelled) throw new InterruptedException("Crafting was cancelled");
    }

    /** The last resort: a small order with loops goes to their solver as a whole. */
    private BulkPlanner.Status start(BulkPlanner.Status status) throws InterruptedException {
        if (status == BulkPlanner.Status.SUCCESS || !loops.gains()) return status;
        var order = new LoopOrder<>(known(), root, request.target(), amounts);
        whole = order.fits() ? order.solve(this::check) : null;
        if (whole == null) return status;
        rootLap = null;
        return BulkPlanner.Status.SUCCESS;
    }

    private boolean findLoops() {
        loops = new GrowthLoops<>(known(), root, amounts);
        return loops.possible();
    }

    private Map<BulkPlanner.Input<Kind>, List<BulkPlanner.Recipe<Kind>>> known() {
        if (known != null) return known;
        // By instance, but in a fixed order. See GrowthLoops.
        known = new Reference2ObjectLinkedOpenHashMap<>(planner.known());
        if (rootLap != null) {
            int[] outside = rootLap.parts().get(0).outside();
            for (int i = 0; i < outside.length; i++) if (outside[i] >= 0) {
                known.put(root.inputs().get(i), known.getOrDefault(rootLap.recipe().inputs().get(outside[i]), List.of()));
            }
        }
        return known;
    }

    private BulkPlanner.Status search() {
        var status = planner.status();
        while (status == BulkPlanner.Status.RUNNING && !cancelled) {
            status = planner.advance(System.nanoTime() + WORKER_SLICE_NANOS);
        }
        return status;
    }

    /** After MISSING: true if no other planner can find a way either. */
    boolean conclusive() {
        if (omitted) return false;
        for (var known : List.copyOf(kinds.values())) for (Kind kind : List.copyOf(known)) {
            if (kind.left != null && wanted.stream().anyMatch(each -> each.test(kind.left))) return false;
        }
        return true;
    }

    void cancel() {
        cancelled = true;
        if (pending instanceof Runnable task) WORKERS.remove(task);
    }

    private Kind kind(ItemStack stack) {
        var known = kinds.computeIfAbsent(stack.getItem(), key -> new ArrayList<>(1));
        for (Kind kind : known) if (!kind.goods && kind.is(stack)) return kind;
        Kind kind = new Kind(stack, ToolWear.of(stack), false);
        known.add(kind);
        return kind;
    }

    private List<BulkPlanner.Recipe<Kind>> producing(BulkPlanner.Input<Kind> input) {
        var result = new ArrayList<BulkPlanner.Recipe<Kind>>();
        for (Route route : ((Group) input.context()).routes()) {
            var recipe = recipe(route);
            if (recipe != null) result.add(recipe);
        }
        return result;
    }

    private BulkPlanner.Recipe<Kind> recipe(Route route) {
        Object key = route.node() >= 0 ? (Object) route.node() : route.recipe();
        var known = recipes.get(key);
        if (known == null) {
            recipes.put(key, known = Optional.ofNullable(build(route)));
            if (known.isEmpty()) omitted = true;
        }
        return known.orElse(null);
    }

    private BulkPlanner.Recipe<Kind> root(Route route) {
        var recipe = recipe(route);
        if (recipe == null || recipe.output().wear == null) return recipe;
        ItemStack output = route.recipe().getResultItem(level.registryAccess());
        Kind goods = new Kind(output, null, true);
        kinds.get(output.getItem()).add(goods);
        // Another id, since the same recipe may also have to make tools for this order.
        var result = new BulkPlanner.Recipe<>((Object) List.of(recipe.id()), goods, output.getCount(), recipe.inputs(), recipe.sides());
        sources.put(result, sources.get(recipe));
        return result;
    }

    private BulkPlanner.Recipe<Kind> build(Route route) {
        Recipe<?> recipe = route.recipe();
        if (!plain(recipe)) return null;
        ItemStack output = recipe.getResultItem(level.registryAccess());
        if (output.isEmpty() || output.getCount() > output.getMaxStackSize()) return null;
        var ingredients = recipeIngredients.apply(recipe).stream().filter(each -> !each.isEmpty()).toList();
        var hints = route.node() < 0 ? Collections.nCopies(ingredients.size(), AUTO)
            : request.nodes().get(route.node()).inputs();
        if (ingredients.isEmpty() || hints.size() != ingredients.size()) return null;

        var groups = new LinkedHashMap<Group, Integer>();
        int[] slots = new int[ingredients.size()];
        int[] amounts = new int[slots.length];
        for (int i = 0; i < slots.length; i++) {
            Group group = group(ingredients.get(i), hints.get(i), route.node(), supportsTools && recipe instanceof CraftingRecipe);
            Integer slot = groups.putIfAbsent(group, groups.size());
            slots[i] = slot == null ? groups.size() - 1 : slot;
            amounts[slots[i]]++;
        }
        // Two at a time need two tools, however many uses are left in one.
        var tools = new HashSet<Kind>();
        for (var group : groups.entrySet()) for (Kind kind : group.getKey().options()) {
            if (kind.wear != null && (amounts[group.getValue()] > 1 || !tools.add(kind))) return null;
        }
        var inputs = new ArrayList<BulkPlanner.Input<Kind>>();
        for (Group group : groups.keySet()) {
            inputs.add(new BulkPlanner.Input<>(group.options(), amounts[inputs.size()], group));
        }
        Kind made = kind(output);
        var sides = new LinkedHashMap<Kind, Long>();
        for (var input : inputs) {
            var left = new HashSet<Kind>();
            for (Kind option : input.options()) left.add(leaves(option));
            if (left.isEmpty() || left.size() == 1 && left.contains(null)) continue;
            // It is only foretold if it does not depend on the choice.
            Kind side = left.iterator().next();
            int count = left.size() > 1 ? 0 : input.options().stream().mapToInt(option -> option.leftCount).min().orElse(0);
            if (count == 0 || side == made) omitted = true;
            else sides.merge(side, (long) count * input.amount(), Long::sum);
        }
        var result = new BulkPlanner.Recipe<>((Object) recipe.getId(), made, Math.min(MAX_USES, made.amount(output)), List.copyOf(inputs), sides);
        sources.put(result, new Source(recipe, slots));
        return result;
    }

    private final Map<BulkPlanner.Recipe<Kind>, Source> sources = new IdentityHashMap<>();

    private boolean plain(Recipe<?> recipe) {
        return supported.test(recipe) && bulkSupported.test(recipe);
    }

    static boolean consumed(ItemStack stack) {
        return !stack.isDamageableItem() && !stack.hasCraftingRemainingItem();
    }

    /** What is left of an ingredient which turns into something else when used, or null. Asks the item, like ToolWear. */
    private Kind leaves(Kind kind) {
        if (kind.asked) return kind.left;
        kind.asked = true;
        ItemStack left = kind.goods || kind.wear != null ? ItemStack.EMPTY : left(kind.stack);
        if (left.isEmpty()) return null;
        Kind other = kind(left);
        if (other == kind || other.wear != null) return null;
        kind.leftCount = left.getCount();
        return kind.left = other;
    }

    /** What a craft leaves of something that is no tool. Empty if that cannot be foretold. */
    static ItemStack left(ItemStack used) {
        if (consumed(used) || used.isDamageableItem()) return ItemStack.EMPTY;
        ItemStack left = used.copyWithCount(1).getCraftingRemainingItem();
        return left.isDamageableItem() || !ItemStack.matches(left, used.copyWithCount(1).getCraftingRemainingItem()) ? ItemStack.EMPTY : left;
    }

    private Group group(Ingredient ingredient, CraftNetwork.Hint hint, int node, boolean crafting) {
        var options = new LinkedHashSet<Kind>();
        collectStockOptions(ingredient, hint, crafting, options);
        var routes = new LinkedHashMap<Recipe<?>, Route>();
        if (hint.producer() >= 0 && hint.producer() < node) {
            level.getRecipeManager().byKey(request.nodes().get(hint.producer()).recipe())
                .ifPresent(recipe -> offer(new Route(recipe, locked.get(hint.producer()) ? hint.producer() : -1),
                    ingredient, hint, crafting, options, routes));
        }
        if (!hint.fixed()) {
            ItemStack[] candidates = ingredient.getItems();
            // Ensure recipes already chosen in the player's tree are not truncated on wide tags.
            if (!preferred.isEmpty() && candidates.length > 16) {
                for (ItemStack candidate : candidates) {
                    if (hint.item() >= 0 && hint.item() != Item.getId(candidate.getItem())) continue;
                    for (Recipe<?> recipe : index.producing(candidate.getItem())) {
                        if (routes.size() >= 64) break;
                        if (preferred.contains(recipe.getId())) {
                            offer(new Route(recipe, -1), ingredient, hint, crafting, options, routes);
                        }
                    }
                }
            }
            int scanned = 0;
            outer: for (ItemStack candidate : candidates) {
                if (hint.item() >= 0 && hint.item() != Item.getId(candidate.getItem())) continue;
                for (Recipe<?> recipe : index.producing(candidate.getItem())) {
                    if (++scanned > 256 || routes.size() >= 64) break outer;
                    offer(new Route(recipe, -1), ingredient, hint, crafting, options, routes);
                }
            }
        }
        var ordered = new ArrayList<>(routes.values());
        // It may also be left over from something else in the order. But nothing is made only for what it leaves.
        if (crafting) {
            for (Kind kind : List.copyOf(stocked)) {
                Kind left = leaves(kind);
                if (left != null && accepts(ingredient, hint, left, true)) options.add(left);
            }
            wanted.add(kind -> accepts(ingredient, hint, kind, true));
        }
        ordered.sort(Comparator.comparing(route -> route.node() < 0 && !preferred.contains(route.recipe().getId())));
        return new Group(List.copyOf(options), hint, ordered);
    }

    private void collectStockOptions(Ingredient ingredient, CraftNetwork.Hint hint, boolean crafting, Set<Kind> options) {
        if (stocked.isEmpty()) return;
        if (ingredient.isSimple()) {
            ItemStack[] candidates = ingredient.getItems();
            if (candidates.length == 0) return;
            if (candidates.length == 1) {
                List<Kind> bucket = stockedByItem.get(candidates[0].getItem());
                if (bucket != null) {
                    for (Kind kind : bucket) {
                        if (accepts(ingredient, hint, kind, crafting)) options.add(kind);
                        else if (!consumed(kind.stack) && ingredient.test(kind.stack)) omitted = true;
                    }
                }
                return;
            }
            if (candidates.length <= stocked.size()) {
                Set<Item> seen = Collections.newSetFromMap(new IdentityHashMap<>(candidates.length * 2));
                List<Kind> matched = null;
                for (ItemStack candidate : candidates) {
                    Item item = candidate.getItem();
                    if (!seen.add(item)) continue;
                    List<Kind> bucket = stockedByItem.get(item);
                    if (bucket == null) continue;
                    for (Kind kind : bucket) {
                        if (accepts(ingredient, hint, kind, crafting)) {
                            if (matched == null) matched = new ArrayList<>(4);
                            matched.add(kind);
                        } else if (!consumed(kind.stack) && ingredient.test(kind.stack)) {
                            omitted = true;
                        }
                    }
                }
                if (matched != null) {
                    if (matched.size() > 1) matched.sort(Comparator.comparingInt(k -> k.stockedOrder));
                    options.addAll(matched);
                }
                return;
            }
        }
        for (Kind kind : stocked) {
            if (accepts(ingredient, hint, kind, crafting)) options.add(kind);
            else if (!consumed(kind.stack) && ingredient.test(kind.stack)) omitted = true;
        }
    }

    private void offer(Route route, Ingredient ingredient, CraftNetwork.Hint hint, boolean crafting, Set<Kind> options,
                       Map<Recipe<?>, Route> routes) {
        if (routes.containsKey(route.recipe()) || !supported.test(route.recipe())) return;
        ItemStack output = route.recipe().getResultItem(level.registryAccess());
        if (output.isEmpty() || !plain(route.recipe()) || !accepts(ingredient, hint, kind(output), crafting)) {
            // Unusual recipes may well produce something suitable once they are really assembled.
            omitted |= output.isEmpty() || !plain(route.recipe()) || !consumed(output);
            return;
        }
        options.add(kind(output));
        routes.put(route.recipe(), route);
    }

    // Only crafting hands tools and containers back.
    private boolean accepts(Ingredient ingredient, CraftNetwork.Hint hint, Kind kind, boolean crafting) {
        ItemStack stack = kind.stack;
        return (consumed(stack) || crafting && (kind.wear != null || leaves(kind) != null)) && (hint.item() < 0 || hint.item() == Item.getId(stack.getItem())) && ingredient.test(stack);
    }

    private Deque<CraftPlanner.Operation> output;
    private CraftPlanner.Operation last;
    private long slots;
    private long peak;

    // False when a recipe does not behave as planned or the order is too long. The output may then be partial.
    boolean emit(Deque<CraftPlanner.Operation> output, Assembler assembler) {
        var held = new IdentityHashMap<Kind, Long>();
        for (var known : kinds.values()) for (Kind kind : known) held.put(kind, kind.held);
        // The planner does not know that loops need their seed, so a cheaper plan may use it up.
        return emit(output, assembler, held) || planner.revert() && emit(output, assembler, held);
    }

    private boolean emit(Deque<CraftPlanner.Operation> output, Assembler assembler, Map<Kind, Long> held) {
        if (whole == null && planner.length() > MAX_STEPS) return false;
        targets.clear();
        held.forEach((kind, count) -> {
            kind.held = count;
            kind.makers.clear();
            kind.loops.clear();
        });
        var batches = unroll(assembler);
        if (batches == null) return false;
        for (Batch batch : batches) {
            batch.output.makers.add(batch);
            batch.sides.keySet().forEach(kind -> kind.makers.add(batch));
            if (batch.lap != null) batch.lap.seed().keySet().forEach(kind -> kind.loops.add(batch));
        }
        // Make intermediates only when the next targets need them. The more targets at a time the faster, as long
        // as everything fits into the inventory.
        if (targets.isEmpty()) return false;
        Deque<CraftPlanner.Operation> best = null;
        long least = Long.MAX_VALUE;
        for (long size = targets.stream().mapToLong(each -> each.times.longValueSaturated()).max().orElse(1); ; size = (size - 1) / 4 + 1) {
            boolean pulled = pullAll(batches, held, targets, size);
            if (pulled && peak < least) {
                least = peak;
                best = this.output;
            }
            if (least <= MAX_SLOTS || size == 1 || this.output.size() > MAX_OPERATIONS || portions(targets, size) > MAX_PORTIONS) break;
        }
        if (best == null) {
            // Rare: the shortcut borrowed something a later step relied on. Completion order works unless a loop
            // finds its seed used up.
            if (!pullAll(batches, held, batches, Long.MAX_VALUE)) return false;
            best = this.output;
        }
        output.addAll(best);
        return true;
    }

    // Totals are exact, but what is held at any one time has to fit into a long. False asks for smaller portions.
    private boolean pullAll(List<Batch> batches, Map<Kind, Long> held, List<Batch> wanted, long size) {
        if (portions(wanted, size) > MAX_PORTIONS) return false;
        restart(batches, held);
        try {
            for (Batch batch : wanted) while (batch.left.signum() > 0) {
                if (!pull(batch, Math.min(size, batch.left.longValueSaturated()))) return false;
            }
            return true;
        } catch (ArithmeticException tooMuch) {
            return false;
        }
    }

    private static long portions(List<Batch> wanted, long size) {
        long sum = 0;
        for (Batch batch : wanted) sum += Math.min(MAX_PORTIONS + 1L, batch.times.ceilDiv(PlannerAmount.of(size)).longValueSaturated());
        return sum;
    }

    private void restart(List<Batch> batches, Map<Kind, Long> held) {
        output = new ArrayDeque<>();
        last = null;
        slots = 0;
        held.forEach((kind, count) -> {
            kind.held = count;
            kind.present = 0;
            store(kind, count);
        });
        peak = 0;
        batches.forEach(Batch::reset);
    }

    private void store(Kind kind, long amount) {
        long size = kind.slot;
        long after = Math.addExact(kind.present, amount);
        slots += SafeMath.ceilDiv(after, size) - SafeMath.ceilDiv(kind.present, size);
        kind.present = after;
        peak = Math.max(peak, slots);
    }

    // The ordered recipe, in several parts if others need what is left over from it.
    private final List<Batch> targets = new ArrayList<>();

    private List<Batch> unroll(Assembler assembler) {
        var batches = new ArrayList<Batch>();
        for (var step : whole != null ? whole : planner.steps()) {
            boolean target = step.recipe() == target();
            var lap = laps.get(step.recipe());
            Batch batch;
            if (lap == null) batch = unroll(step, target, assembler);
            else {
                batch = new Batch(step, lap);
                for (var part : lap.parts()) {
                    var times = step.times().multiply(part.times());
                    var supplies = new ArrayList<Map<Kind, PlannerAmount>>();
                    for (int i = 0; i < part.outside().length; i++) {
                        Kind inside = part.inside().get(i);
                        supplies.add(inside == null ? step.supplies().get(part.outside()[i])
                            : Map.of(inside, times.multiply(part.recipe().inputs().get(i).amount())));
                    }
                    Batch each = unroll(new BulkPlanner.Step<>(part.recipe(), times, supplies),
                        target && part.recipe().output() == batch.output, assembler);
                    if (each == null) return null;
                    batch.parts.add(each);
                }
            }
            if (batch == null) return null;
            batches.add(batch);
            if (target) targets.add(batch);
        }
        return batches;
    }

    private Batch unroll(BulkPlanner.Step<Kind> step, boolean target, Assembler assembler) {
        Source source = sources.get(step.recipe());
        var batch = new Batch(step, null);
        var supplies = new ArrayList<Deque<Map.Entry<Kind, PlannerAmount>>>();
        for (var supply : step.supplies()) {
            var queue = new ArrayDeque<Map.Entry<Kind, PlannerAmount>>();
            supply.forEach((kind, amount) -> queue.add(new AbstractMap.SimpleEntry<>(kind, amount)));
            supplies.add(queue);
        }
        int[] perCraft = new int[supplies.size()];
        for (int slot : source.slots()) perCraft[slot]++;
        var known = new HashMap<List<Kind>, CraftPlanner.Operation>();
        for (var left = step.times(); left.signum() > 0; ) {
            // As long as no material runs out, every craft uses the same inputs.
            var same = left;
            for (int i = 0; i < perCraft.length; i++) {
                var supply = supplies.get(i).peek();
                if (supply == null) return null;
                same = same.min(supply.getValue().divide(PlannerAmount.of(perCraft[i])));
            }
            var count = same.max(PlannerAmount.ONE);
            var used = new Kind[source.slots().length];
            for (int i = 0; i < used.length; i++) {
                var queue = supplies.get(source.slots()[i]);
                var supply = queue.peek();
                if (supply == null) return null;
                used[i] = supply.getKey();
                supply.setValue(supply.getValue().subtract(count));
                if (supply.getValue().isZero()) queue.remove();
            }
            var craft = known.get(Arrays.asList(used));
            if (craft == null) {
                var inputs = new ArrayList<ItemStack>(used.length);
                for (Kind kind : used) inputs.add(kind.stack.copy());
                craft = assembler.assemble(source.recipe(), inputs, target);
                if (craft == null || !craft.repeatable() || batch.output.amount(craft.output()) < step.recipe().yield()
                    || !batch.output.is(craft.output())) return null;
                known.put(Arrays.asList(used), craft);
            }
            batch.crafts.add(new Run(craft, used, count));
            left = left.subtract(count);
        }
        return batch;
    }

    // Some crafts, or laps of a loop.
    private boolean pull(Batch batch, long times) {
        if (batch.left.compareTo(PlannerAmount.of(times)) < 0 || output.size() > MAX_OPERATIONS) return false;
        batch.active = true;
        batch.left = batch.left.subtract(times);
        while (times > 0) {
            long count = times;
            if (batch.lap != null) {
                // Every lap returns more than it took, so the next ones can be larger.
                for (var seed : batch.lap.seed().entrySet()) count = Math.min(count, seed.getKey().held / seed.getValue());
                if (count == 0) return false;
                for (var run : batch.lap.runs()) if (!pull(batch.parts.get(run.part()), Math.multiplyExact(count, run.count()))) return false;
            } else {
                Run run = batch.crafts.get(batch.current);
                count = Math.min(count, run.left.longValueSaturated());
                run.left = run.left.subtract(count);
                long crafts = count;
                if (run.left.isZero()) batch.current++;
                for (var input : run.inputs.entrySet()) if (!take(input.getKey(), Math.multiplyExact(count, input.getValue()))) return false;
                run.inputs.forEach((kind, amount) -> store(kind, -amount * crafts));
                long made = Math.multiplyExact(count, batch.yield);
                batch.output.held = Math.addExact(batch.output.held, made);
                store(batch.output, made);
                for (var input : run.inputs.entrySet()) if (input.getKey().left != null) {
                    Kind left = input.getKey().left;
                    long back = Math.multiplyExact(count, (long) input.getValue() * input.getKey().leftCount);
                    left.held = Math.addExact(left.held, back);
                    store(left, back);
                }
                // Copies can only be used once they are made.
                boolean merge = last == run.craft && !run.inputs.containsKey(batch.output)
                    && output.getLast().times() <= Long.MAX_VALUE - count;
                long before = merge ? output.removeLast().times() : 0;
                output.add(run.craft.times(before + count));
                last = run.craft;
            }
            times -= count;
        }
        batch.active = false;
        return true;
    }

    private boolean take(Kind kind, long amount) {
        while (true) {
            Batch maker = null;
            long missing = amount - kind.held;
            // Loops go first while their seed is still there.
            for (Batch loop : kind.loops) {
                long seed = loop.lap.seed().get(kind);
                if (loop.active || loop.left.isZero() || kind.held - amount >= seed) continue;
                maker = loop;
                missing = amount + seed - kind.held;
            }
            if (maker == null && missing <= 0) break;
            if (maker == null) for (Batch each : kind.makers) {
                if (!each.active && each.left.signum() > 0) {
                    maker = each;
                    break;
                }
            }
            if (maker == null) return false;
            long left = maker.left.longValueSaturated();
            long each = maker.output == kind ? maker.yield : maker.sides.getOrDefault(kind, 0L);
            long needed = each > 0 ? (missing - 1) / each + 1 : left;
            if (!pull(maker, Math.min(needed, left))) return false;
        }
        kind.held -= amount;
        return true;
    }
}
