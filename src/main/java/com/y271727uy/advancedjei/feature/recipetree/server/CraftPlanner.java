package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.api.autocraft.AutoCraftSimulation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStation;
import com.y271727uy.advancedjei.feature.recipetree.core.util.ToolWear;
import com.y271727uy.advancedjei.feature.recipetree.core.plan.BulkPlanner;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import java.util.*;

// Simulate against a private ledger. No inventory changes until the entire plan succeeds.
final class CraftPlanner {
    // The same craft {@code times} in a row. All inputs for that are in stock when it starts. {@code tools} has a bit
    // for each input that is handed back, where any item will do that is the same apart from its wear.
    record Operation(
        Recipe<?> recipe,
        List<ItemStack> inputs,
        ItemStack output,
        boolean target,
        boolean batchable,
        boolean repeatable,
        int tools,
        long times
    ) {
        Operation times(long count) {
            return new Operation(recipe, inputs, output, target, batchable, repeatable, tools, count);
        }

        boolean tool(int input) { return (tools & 1 << input) != 0; }

        boolean canCross(Operation other) {
            if (!other.batchable) return false;
            for (var input : inputs) {
                if (ItemStack.isSameItemSameTags(input, other.output)) return false;
            }
            return true;
        }

        boolean sameBatch(Operation other) {
            if (times != 1 || other.times != 1 || !batchable || !other.batchable || recipe != other.recipe || target != other.target
                || inputs.size() != other.inputs.size() || !ItemStack.matches(output, other.output)) return false;
            for (int i = 0; i < inputs.size(); i++) {
                if (!ItemStack.matches(inputs.get(i), other.inputs.get(i))) return false;
            }
            return true;
        }
    }

    private static final int MAX_OPERATIONS = 4096;
    // Longer orders of ordinary recipes are better off with the whole-order planner, which combines crafts.
    private static final int MAX_SINGLE_CRAFTS = 256;
    private static final CraftNetwork.Hint AUTO = new CraftNetwork.Hint(-1, -1, false);

    private final CraftNetwork.Request request;
    private final AbstractContainerMenu menu;
    final CraftStation station;
    final AutoCraftStation<AbstractContainerMenu> customStation;
    final Deque<Operation> operations = new ArrayDeque<>();
    private final List<ItemStack> stock = new ArrayList<>();
    private final Map<Item, List<ItemStack>> stockByItem = new IdentityHashMap<>();
    private final Deque<Frame> stack = new ArrayDeque<>();
    private long remaining;
    private final List<ItemStack> initialStock;

    // Deterministic hint fast path (GTNH NEI style: linear tree execution without backtracking).
    private boolean deterministicActive = true;
    private Recipe<?>[] hintRecipes;

    // Whole-order planning by quantity. Orders it cannot settle go to the backtracking fallback.
    private boolean bulkActive = true;
    private BulkCraft bulk;

    // General backtracking fallback with local branch-point rollback.
    private final Deque<Branch> branches = new ArrayDeque<>();
    private int pendingChoice = -1;
    private boolean pendingRouteStage;
    private List<Recipe<?>> pendingRoutes;
    private int[] pendingRouteNodes;
    private List<ItemStack> targetCheckpoint;
    private int targetSavedOperations;
    private int retries;
    private int work;
    private ServerRecipeIndex index;

    private static final class Frame {
        final int index;
        final Recipe<?> recipe;
        final List<Ingredient> ingredients;
        final List<CraftNetwork.Hint> hints;
        final List<ItemStack> inputs;
        final List<Integer> order;
        int next;

        Frame(int index, Recipe<?> recipe, List<Ingredient> rawIngredients, CraftNetwork.Request request) {
            this.index = index;
            this.recipe = recipe;
            List<Ingredient> nonEmpty = new ArrayList<>();
            for (Ingredient ingredient : rawIngredients) {
                if (!ingredient.isEmpty()) nonEmpty.add(ingredient);
            }
            ingredients = nonEmpty;
            int count = ingredients.size();
            inputs = new ArrayList<>(Collections.nCopies(count, ItemStack.EMPTY));
            hints = index < 0 ? Collections.nCopies(count, AUTO) : request.nodes().get(index).inputs();
            order = new ArrayList<>(count);
            if (hints.size() != count) return;
            int[] weights = new int[count];
            for (int i = 0; i < count; i++) {
                order.add(i);
                weights[i] = hints.get(i).item() >= 0 ? 0 : ingredients.get(i).getItems().length;
            }
            // Allocate exact inputs before tags, preserving the original grid positions.
            if (count > 1) {
                order.sort(Comparator.comparingInt(i -> weights[i]));
            }
        }

        private Frame(Frame source) {
            this.index = source.index;
            this.recipe = source.recipe;
            this.ingredients = source.ingredients;
            this.hints = source.hints;
            this.order = source.order;
            this.next = source.next;
            this.inputs = new ArrayList<>(source.inputs.size());
            for (ItemStack item : source.inputs) {
                this.inputs.add(item.isEmpty() ? ItemStack.EMPTY : item.copy());
            }
        }

        Frame snapshot() {
            return new Frame(this);
        }

        int slot() { return order.get(next); }

        void accept(ItemStack item) {
            inputs.set(slot(), item);
            next++;
        }
    }

    private static final class Branch {
        final boolean routeStage;
        int nextChoice;
        final int totalChoices;
        final int savedOperations;
        final long savedRemaining;
        final List<ItemStack> savedStock;
        final List<Frame> savedStack;
        final List<Recipe<?>> savedRoutes;
        final int[] savedRouteNodes;

        Branch(
            boolean routeStage,
            int totalChoices,
            int savedOperations,
            long savedRemaining,
            List<ItemStack> savedStock,
            Deque<Frame> stack,
            List<Recipe<?>> savedRoutes,
            int[] savedRouteNodes
        ) {
            this.routeStage = routeStage;
            this.nextChoice = 1;
            this.totalChoices = totalChoices;
            this.savedOperations = savedOperations;
            this.savedRemaining = savedRemaining;
            this.savedStock = savedStock;
            this.savedStack = new ArrayList<>(stack.size());
            for (Frame frame : stack) {
                this.savedStack.add(frame.snapshot());
            }
            this.savedRoutes = savedRoutes;
            this.savedRouteNodes = savedRouteNodes;
        }
    }

    private CraftStop stop = CraftStop.ERROR;

    @SuppressWarnings("unchecked")
    private static AutoCraftStation<AbstractContainerMenu> castStation(AutoCraftStation<?> station) {
        return (AutoCraftStation<AbstractContainerMenu>) station;
    }

    CraftPlanner(ServerPlayer player, CraftNetwork.Request request) {
        this.request = request;
        // Single crafts never get far enough for the difference to matter.
        remaining = request.target().longValueSaturated();
        menu = player.containerMenu;
        var override = AutoCraftRegistry.findOverride(menu);
        if (override != null) {
            station = null;
            customStation = castStation(override);
        } else {
            station = CraftStation.find(menu);
            customStation = station == null ? castStation(AutoCraftRegistry.findFallback(menu)) : null;
        }
        initialStock = ServerInventory.snapshot(player);
        loadInitialStock();
    }

    private void loadInitialStock() {
        stock.clear();
        stockByItem.clear();
        for (var item : initialStock) credit(item);
    }

    boolean ready() { return remaining <= 0; }

    /** Why {@link #advance} gave up. */
    CraftStop stop() { return stop; }

    private boolean stop(CraftStop reason) {
        stop = reason;
        return false;
    }

    /** Stop work in the background. The planner is of no use afterwards. */
    void cancel() { if (bulk != null) bulk.cancel(); }

    boolean inventoryUnchanged(ServerPlayer player) {
        var current = ServerInventory.snapshot(player);
        if (initialStock.size() != current.size()) return false;
        for (int i = 0; i < current.size(); i++) {
            if (!ItemStack.matches(initialStock.get(i), current.get(i))) return false;
        }
        return true;
    }

    static List<Ingredient> ingredients(Recipe<?> recipe) {
        return AutoCraftRegistry.ingredients(recipe);
    }

    private List<Ingredient> ingredientsFor(Recipe<?> recipe) {
        if (customStation != null) {
            var custom = customStation.ingredients(recipe);
            return custom != null ? custom : List.of();
        }
        return recipe.getIngredients();
    }

    private boolean supported(Recipe<?> recipe) {
        if (recipe == null) return false;
        var ingredients = ingredientsFor(recipe);
        if (ingredients.isEmpty() || ingredients.size() > CraftNetwork.MAX_INPUTS) return false;
        if (station != null) {
            return ingredients.size() <= 9
                && (recipe instanceof ShapedRecipe || recipe instanceof ShapelessRecipe)
                && recipe.canCraftInDimensions(station.grid().getWidth(), station.grid().getHeight());
        }
        return customStation != null && customStation.supportsRecipe(menu, recipe);
    }

    private boolean bulkSupported(Recipe<?> recipe) {
        if (!supported(recipe) || recipe.isSpecial()) return false;
        if (station != null) {
            return recipe.getClass() == ShapedRecipe.class || recipe.getClass() == ShapelessRecipe.class;
        }
        return customStation != null && customStation.isBulkPlannable(recipe);
    }

    boolean advance(ServerPlayer player, long deadline) {
        if (deterministicActive) {
            if (advanceDeterministic(player, deadline)) {
                return true;
            }
            // Fall back cleanly to the whole-order and backtracking planners.
            deterministicActive = false;
            operations.clear();
            stack.clear();
            branches.clear();
            pendingChoice = -1;
            pendingRouteStage = false;
            pendingRoutes = null;
            pendingRouteNodes = null;
            targetCheckpoint = null;
            remaining = request.target().longValueSaturated();
            loadInitialStock();
            if (System.nanoTime() - deadline >= 0) return true;
        }

        if (index == null) index = ServerRecipeIndex.get(player);
        if (index != ServerRecipeIndex.get(player)) return stop(CraftStop.RELOADED);
        if (!index.ready(player)) return true;
        if (bulkActive) {
            if (bulk == null) bulk = BulkCraft.create(request, initialStock, index, player.serverLevel(),
                this::supported, this::bulkSupported, this::ingredientsFor, station != null);
            if (bulk != null) {
                var status = bulk.advance(deadline);
                if (status == BulkPlanner.Status.RUNNING) return true;
                if (status == BulkPlanner.Status.SUCCESS && bulk.emit(operations,
                    (recipe, inputs, target) -> assemble(player, recipe, inputs, target, false))) {
                    remaining = 0;
                    return true;
                }
                operations.clear();
                if (status == BulkPlanner.Status.MISSING && bulk.conclusive()) return stop(CraftStop.MISSING);
            }
            bulkActive = false;
            bulk = null;
            if (System.nanoTime() - deadline >= 0) return true;
        }
        do {
            if (++work > 100000 || operations.size() >= MAX_OPERATIONS || stock.size() > 128) return stop(CraftStop.TOO_COMPLEX);
            if (stack.isEmpty()) {
                targetCheckpoint = copyStockList(stock);
                targetSavedOperations = operations.size();
                branches.clear();
                pendingChoice = -1;
                pendingRouteStage = false;
                pendingRoutes = null;
                pendingRouteNodes = null;
                retries = 0;
                int root = request.nodes().size() - 1;
                if (!push(root, player.serverLevel().getRecipeManager().byKey(request.nodes().get(root).recipe()).orElse(null))) {
                    return stop(CraftStop.UNSUPPORTED);
                }
            }
            Frame frame = stack.peek();
            boolean ok = frame.next == frame.order.size() ? finish(player, frame) : allocate(player, frame);
            if (!ok && !retry()) return stop(retries > 128 ? CraftStop.TOO_COMPLEX : CraftStop.MISSING);
            if (ok && stack.isEmpty()) {
                repeatTarget(targetCheckpoint, targetSavedOperations, retries);
                targetCheckpoint = null;
                branches.clear();
            }
        } while (!ready() && System.nanoTime() - deadline < 0);
        return true;
    }

    private boolean advanceDeterministic(ServerPlayer player, long deadline) {
        if (hintRecipes == null) {
            var manager = player.serverLevel().getRecipeManager();
            int count = request.nodes().size();
            hintRecipes = new Recipe<?>[count];
            for (int i = 0; i < count; i++) {
                Recipe<?> recipe = manager.byKey(request.nodes().get(i).recipe()).orElse(null);
                hintRecipes[i] = supported(recipe) ? recipe : null;
            }
        }
        int root = hintRecipes.length - 1;
        if (root < 0 || hintRecipes[root] == null || feedsItself(player, hintRecipes[root])) return false;
        Set<Recipe<?>> active = Collections.newSetFromMap(new IdentityHashMap<>(16));
        do {
            if (++work > 100000 || operations.size() >= MAX_OPERATIONS || stock.size() > 128) return false;
            List<ItemStack> beforeStock = copyStockList(stock);
            int beforeOps = operations.size();
            active.clear();
            ItemStack produced = craftNodeDeterministic(player, root, 0, active, true);
            if (produced == null) return false;
            // An order which cannot fit is left to the whole-order planner right away.
            if (beforeOps == 0) {
                long rounds = (remaining - 1) / produced.getCount() + 1;
                boolean repeatable = operations.stream().allMatch(Operation::repeatable);
                boolean combinable = repeatable || operations.stream().allMatch(CraftPlanner::combinable);
                // Single crafts follow the exact state of a tool, which cannot be foretold.
                if (combinable && !repeatable) return false;
                int limit = combinable ? MAX_SINGLE_CRAFTS : MAX_OPERATIONS;
                if (remaining > 0 && rounds > limit / operations.size()) return false;
            }
            repeatTarget(beforeStock, beforeOps, 0);
        } while (!ready() && System.nanoTime() - deadline < 0);
        return true;
    }

    // Whether the whole-order planner can deal with this craft.
    private static boolean combinable(Operation op) {
        if (op.repeatable()) return true;
        if (op.recipe().getClass() != ShapedRecipe.class && op.recipe().getClass() != ShapelessRecipe.class) return false;
        for (ItemStack input : op.inputs()) if (!BulkCraft.consumed(input) && ToolWear.of(input) == null) return false;
        return true;
    }

    // Copying recipes, such as those for smithing templates, are ordered by what they gain.
    private boolean feedsItself(ServerPlayer player, Recipe<?> recipe) {
        ItemStack output = recipe.getResultItem(player.serverLevel().registryAccess());
        if (output.isEmpty()) return false;
        for (Ingredient ingredient : ingredientsFor(recipe)) {
            ItemStack[] items = ingredient.getItems();
            if (items.length == 1 && items[0].is(output.getItem()) && ingredient.test(output)) return true;
        }
        return false;
    }

    private ItemStack craftNodeDeterministic(
        ServerPlayer player,
        int nodeIndex,
        int depth,
        Set<Recipe<?>> active,
        boolean isRoot
    ) {
        if (depth >= 13 || operations.size() >= MAX_OPERATIONS || stock.size() > 128) return null;
        Recipe<?> recipe = hintRecipes[nodeIndex];
        if (recipe == null || !active.add(recipe)) return null;
        try {
            Frame frame = new Frame(nodeIndex, recipe, ingredientsFor(recipe), request);
            if (frame.order.isEmpty()) return null;
            for (int step = 0; step < frame.order.size(); step++) {
                int slot = frame.slot();
                var ingredient = frame.ingredients.get(slot);
                var hint = frame.hints.get(slot);
                ItemStack taken = takeBestFromStock(hint, ingredient);
                if (taken != null) {
                    frame.accept(taken);
                    continue;
                }
                int producer = hint.producer();
                if (producer < 0 || producer >= nodeIndex) return null;
                ItemStack crafted = craftNodeDeterministic(player, producer, depth + 1, active, false);
                if (crafted == null || !matches(hint, ingredient, crafted)) return null;
                ItemStack handoff = crafted.copy();
                frame.accept(handoff.split(1));
                credit(handoff);
            }
            return assembleFrame(player, frame, isRoot);
        } finally {
            active.remove(recipe);
        }
    }

    private ItemStack takeBestFromStock(CraftNetwork.Hint hint, Ingredient ingredient) {
        ItemStack best = null;
        if (hint.item() >= 0) {
            List<ItemStack> bucket = stockByItem.get(Item.byId(hint.item()));
            if (bucket != null) {
                for (ItemStack candidate : bucket) {
                    if (!ingredient.test(candidate)) continue;
                    if (!candidate.hasTag()) {
                        best = candidate;
                        break;
                    }
                    if (best == null) best = candidate;
                }
            }
        } else if (ingredient.isSimple()) {
            ItemStack[] candidates = ingredient.getItems();
            if (candidates.length == 1) {
                List<ItemStack> bucket = stockByItem.get(candidates[0].getItem());
                if (bucket != null) {
                    for (ItemStack candidate : bucket) {
                        if (!ingredient.test(candidate)) continue;
                        if (!candidate.hasTag()) {
                            best = candidate;
                            break;
                        }
                        if (best == null) best = candidate;
                    }
                }
            } else if (candidates.length > 0 && candidates.length <= stockByItem.size() * 2) {
                Set<Item> seen = Collections.newSetFromMap(new IdentityHashMap<>(candidates.length * 2));
                outer: for (ItemStack option : candidates) {
                    Item item = option.getItem();
                    if (!seen.add(item)) continue;
                    List<ItemStack> bucket = stockByItem.get(item);
                    if (bucket == null) continue;
                    for (ItemStack candidate : bucket) {
                        if (!ingredient.test(candidate)) continue;
                        if (!candidate.hasTag()) {
                            best = candidate;
                            break outer;
                        }
                        if (best == null) best = candidate;
                    }
                }
            } else if (candidates.length > 0) {
                for (ItemStack candidate : stock) {
                    if (!ingredient.test(candidate)) continue;
                    if (!candidate.hasTag()) {
                        best = candidate;
                        break;
                    }
                    if (best == null) best = candidate;
                }
            }
        } else {
            for (ItemStack candidate : stock) {
                if (!ingredient.test(candidate)) continue;
                if (!candidate.hasTag()) {
                    best = candidate;
                    break;
                }
                if (best == null) best = candidate;
            }
        }
        if (best == null) return null;
        Item key = best.getItem();
        ItemStack taken = best.split(1);
        if (best.isEmpty()) removeStock(key, best);
        return taken;
    }

    private boolean push(int node, Recipe<?> recipe) {
        if (stack.size() >= 13 || !supported(recipe)) return false;
        for (Frame parent : stack) if (parent.recipe == recipe) return false;
        Frame frame = new Frame(node, recipe, ingredientsFor(recipe), request);
        if (frame.order.isEmpty()) return false;
        stack.push(frame);
        return true;
    }

    // Rewind directly to the nearest branching decision without replaying earlier frames.
    private boolean retry() {
        if (++retries > 128 || branches.isEmpty()) return false;
        Branch branch = branches.peek();
        while (operations.size() > branch.savedOperations) operations.removeLast();
        stock.clear();
        for (ItemStack item : branch.savedStock) stock.add(item.copy());
        rebuildStockIndex();
        stack.clear();
        for (int i = branch.savedStack.size() - 1; i >= 0; i--) {
            stack.push(branch.savedStack.get(i).snapshot());
        }
        remaining = branch.savedRemaining;
        pendingChoice = branch.nextChoice++;
        pendingRouteStage = branch.routeStage;
        pendingRoutes = branch.savedRoutes;
        pendingRouteNodes = branch.savedRouteNodes;
        if (branch.nextChoice >= branch.totalChoices) {
            branches.pop();
        }
        return true;
    }

    // Repeat a verified target trace when every operation is repeatable and no
    // intermediate produced in the trace has net depletion across the cycle.
    private void repeatTarget(List<ItemStack> beforeStock, int beforeOps, int targetRetries) {
        if (beforeStock == null) return;
        int length = operations.size() - beforeOps;
        if (remaining <= 0 || targetRetries != 0 || length <= 0 || length > CraftBatch.MAX_SIZE) return;
        int yieldCount = operations.getLast().output().getCount();
        if (beforeStock.size() != stock.size() || MAX_OPERATIONS - operations.size() < length) return;
        var trace = new ArrayDeque<Operation>(length);
        var it = operations.descendingIterator();
        for (int i = 0; i < length; i++) {
            Operation op = it.next();
            if (!op.repeatable()) return;
            trace.addFirst(op);
        }
        int[] consumed = new int[stock.size()];
        int[] available = new int[stock.size()];
        for (int i = 0; i < stock.size(); i++) {
            var item = stock.get(i);
            var before = beforeStock.get(i);
            if (!ItemStack.isSameItemSameTags(before, item)) return;
            int delta = before.getCount() - item.getCount();
            if (delta < 0) return;
            consumed[i] = delta;
            available[i] = item.getCount();
        }
        for (Operation op : trace) {
            if (op.target()) continue;
            for (int i = 0; i < beforeStock.size(); i++) {
                if (consumed[i] > 0 && ItemStack.isSameItemSameTags(beforeStock.get(i), op.output())) {
                    return;
                }
            }
        }
        int copies = CraftBatch.copies(remaining, yieldCount, MAX_OPERATIONS - operations.size(),
            length, consumed, available);
        if (copies == 0) return;
        for (int i = 0; i < stock.size(); i++) stock.get(i).shrink(consumed[i] * copies);
        if (stock.removeIf(ItemStack::isEmpty)) rebuildStockIndex();
        for (int i = 0; i < copies; i++) operations.addAll(trace);
        remaining -= copies * yieldCount;
    }

    private boolean allocate(ServerPlayer player, Frame frame) {
        if (pendingChoice >= 0 && pendingRouteStage) {
            int pick = pendingChoice;
            List<Recipe<?>> routes = pendingRoutes;
            int[] nodes = pendingRouteNodes;
            pendingChoice = -1;
            pendingRouteStage = false;
            pendingRoutes = null;
            pendingRouteNodes = null;
            return push(nodes[pick], routes.get(pick));
        }

        int slot = frame.slot();
        var ingredient = frame.ingredients.get(slot);
        var hint = frame.hints.get(slot);
        var available = new ArrayList<ItemStack>();
        if (hint.item() >= 0) {
            List<ItemStack> bucket = stockByItem.get(Item.byId(hint.item()));
            if (bucket != null) {
                for (var item : bucket) if (ingredient.test(item)) available.add(item);
            }
        } else if (ingredient.isSimple()) {
            ItemStack[] candidates = ingredient.getItems();
            if (candidates.length == 1) {
                List<ItemStack> bucket = stockByItem.get(candidates[0].getItem());
                if (bucket != null) {
                    for (var item : bucket) if (ingredient.test(item)) available.add(item);
                }
            } else if (candidates.length > 0 && candidates.length <= stockByItem.size() * 2) {
                Set<Item> seen = Collections.newSetFromMap(new IdentityHashMap<>(candidates.length * 2));
                for (ItemStack option : candidates) {
                    Item item = option.getItem();
                    if (!seen.add(item)) continue;
                    List<ItemStack> bucket = stockByItem.get(item);
                    if (bucket == null) continue;
                    for (var stack : bucket) if (ingredient.test(stack)) available.add(stack);
                }
            } else if (candidates.length > 0) {
                for (var item : stock) if (ingredient.test(item)) available.add(item);
            }
        } else {
            for (var item : stock) if (ingredient.test(item)) available.add(item);
        }
        if (available.size() > 1) available.sort(Comparator.comparing(ItemStack::hasTag));
        boolean mayCraft = !hint.fixed() || hint.producer() >= 0;
        if (!available.isEmpty()) {
            int total = available.size() + (mayCraft ? 1 : 0);
            int pick = pendingChoice >= 0 ? pendingChoice : 0;
            pendingChoice = -1;
            pendingRouteStage = false;
            if (pick == 0 && total > 1) {
                branches.push(new Branch(false, total, operations.size(), remaining,
                    copyStockList(stock), stack, null, null));
            }
            if (pick < available.size()) {
                ItemStack selected = available.get(pick);
                Item selectedItem = selected.getItem();
                frame.accept(selected.split(1));
                if (selected.isEmpty()) removeStock(selectedItem, selected);
                return true;
            }
        } else {
            pendingChoice = -1;
            pendingRouteStage = false;
        }
        if (!mayCraft || stack.size() >= 13) return false;

        var options = new LinkedHashMap<Recipe<?>, Integer>();
        if (hint.producer() >= 0 && hint.producer() < frame.index) {
            var id = request.nodes().get(hint.producer()).recipe();
            player.serverLevel().getRecipeManager().byKey(id).filter(this::supported)
                .ifPresent(recipe -> options.put(recipe, hint.producer()));
        }
        Set<Recipe<?>> directReady = null;
        if (!hint.fixed()) {
            int scanned = 0;
            Item singleOutputItem = null;
            boolean multipleOutputItems = false;
            outer: for (var candidate : ingredient.getItems()) {
                Item candidateItem = candidate.getItem();
                if (hint.item() >= 0 && hint.item() != Item.getId(candidateItem)) continue;
                if (singleOutputItem == null) singleOutputItem = candidateItem;
                else if (singleOutputItem != candidateItem) multipleOutputItems = true;
                for (var recipe : index.producing(candidateItem)) {
                    if (++scanned > 256 || options.size() >= 64) break outer;
                    if (supported(recipe) && matches(hint, ingredient, recipe.getResultItem(player.serverLevel().registryAccess()))) {
                        options.putIfAbsent(recipe, -1);
                    }
                }
            }
            if (!multipleOutputItems && singleOutputItem != null && options.size() > 1) {
                directReady = index.directReady(singleOutputItem, stockByItem);
            }
        }
        for (var ancestor : stack) options.remove(ancestor.recipe);
        if (options.isEmpty()) return false;
        if (options.size() == 1) {
            var only = options.entrySet().iterator().next();
            return push(only.getValue(), only.getKey());
        }

        var routes = new ArrayList<>(options.keySet());
        var scores = new IdentityHashMap<Recipe<?>, Integer>(routes.size() * 2);
        if (directReady != null && !directReady.isEmpty()) {
            boolean hasReady = false;
            for (var route : routes) {
                if (directReady.contains(route)) {
                    int missing = missingInputs(route);
                    scores.put(route, missing);
                    if (missing == 0) hasReady = true;
                }
            }
            for (var route : routes) {
                if (!scores.containsKey(route)) {
                    scores.put(route, hasReady ? 10 : 1 + missingInputs(route));
                }
            }
        } else {
            for (var route : routes) scores.put(route, missingInputs(route));
        }
        routes.sort(Comparator.comparingInt(scores::get));
        int[] routeNodes = new int[routes.size()];
        for (int i = 0; i < routes.size(); i++) {
            routeNodes[i] = options.get(routes.get(i));
        }
        branches.push(new Branch(true, routes.size(), operations.size(), remaining,
            copyStockList(stock), stack, routes, routeNodes));
        return push(routeNodes[0], routes.get(0));
    }

    private int missingInputs(Recipe<?> recipe) {
        int missing = 0;
        for (var input : ingredientsFor(recipe)) {
            if (!input.isEmpty() && !hasMatchingStock(input)) missing++;
        }
        return missing;
    }

    private boolean hasMatchingStock(Ingredient input) {
        if (stock.isEmpty()) return false;
        if (input.isSimple()) {
            ItemStack[] candidates = input.getItems();
            if (candidates.length == 0) return false;
            if (candidates.length <= stockByItem.size() * 2) {
                for (ItemStack candidate : candidates) {
                    if (stockByItem.containsKey(candidate.getItem())) return true;
                }
                return false;
            }
            for (List<ItemStack> bucket : stockByItem.values()) {
                if (!bucket.isEmpty() && input.test(bucket.get(0))) return true;
            }
            return false;
        }
        for (ItemStack item : stock) {
            if (input.test(item)) return true;
        }
        return false;
    }

    private static boolean matches(CraftNetwork.Hint hint, Ingredient ingredient, ItemStack stack) {
        return (hint.item() == -1 || hint.item() == Item.getId(stack.getItem())) && ingredient.test(stack);
    }

    private static List<ItemStack> copyStockList(List<ItemStack> source) {
        List<ItemStack> copy = new ArrayList<>(source.size());
        for (ItemStack item : source) copy.add(item.copy());
        return copy;
    }

    private void credit(ItemStack item) {
        if (item.isEmpty()) return;
        List<ItemStack> bucket = stockByItem.get(item.getItem());
        if (bucket != null) {
            for (var existing : bucket) {
                if (ItemStack.isSameItemSameTags(existing, item)) {
                    existing.grow(item.getCount());
                    return;
                }
            }
        }
        addStock(item.copy());
    }

    private void addStock(ItemStack copy) {
        stock.add(copy);
        stockByItem.computeIfAbsent(copy.getItem(), ignored -> new ArrayList<>(2)).add(copy);
    }

    private void removeStock(Item key, ItemStack item) {
        stock.remove(item);
        List<ItemStack> bucket = stockByItem.get(key);
        if (bucket != null) {
            bucket.remove(item);
            if (bucket.isEmpty()) stockByItem.remove(key);
        }
    }

    private void rebuildStockIndex() {
        stockByItem.clear();
        for (ItemStack item : stock) {
            stockByItem.computeIfAbsent(item.getItem(), ignored -> new ArrayList<>(2)).add(item);
        }
    }

    private ItemStack assembleFrame(ServerPlayer player, Frame frame, boolean isRoot) {
        Operation operation = assemble(player, frame.recipe, frame.inputs, isRoot, true);
        if (operation == null) return null;
        operations.add(operation);
        if (isRoot) remaining -= operation.output().getCount();
        return operation.output();
    }

    // Check one craft against the real recipe.
    private Operation assemble(ServerPlayer player, Recipe<?> planned, List<ItemStack> inputs,
                               boolean isRoot, boolean creditRemainders) {
        var level = player.serverLevel();
        ItemStack output;
        boolean batchable = false;
        boolean repeatable = true;
        int tools = 0;
        if (station != null && planned instanceof CraftingRecipe recipe) {
            int width = station.grid().getWidth();
            int stride = recipe instanceof ShapedRecipe shaped ? shaped.getWidth() : width;
            var items = NonNullList.withSize(station.grid().getContainerSize(), ItemStack.EMPTY);
            int input = 0;
            if (stride < 1) return null;
            for (int i = 0; i < recipe.getIngredients().size(); i++) {
                if (recipe.getIngredients().get(i).isEmpty()) continue;
                int dest = i / stride * width + i % stride;
                if (dest >= items.size()) return null;
                items.set(dest, inputs.get(input++).copy());
            }
            var grid = new TransientCraftingContainer(menu, width, station.grid().getHeight(), items);
            if (!recipe.matches(grid, level)) return null;
            output = recipe.assemble(grid, level.registryAccess());
            // QUICK_MOVE repeats until the grid is exhausted. Only use it for
            // ordinary recipes whose slots all lose exactly one item per craft.
            batchable = recipe.getClass() == ShapedRecipe.class || recipe.getClass() == ShapelessRecipe.class;
            repeatable = batchable;
            if (batchable) {
                for (ItemStack used : inputs) {
                    if (used.isDamageableItem()) {
                        batchable = false;
                        repeatable = false;
                        break;
                    }
                }
            }
            var remainders = recipe.getRemainingItems(grid);
            for (var remainder : remainders) {
                if (!remainder.isEmpty()) {
                    batchable = false;
                    repeatable = false;
                }
                if (creditRemainders) credit(remainder);
            }
            // The whole-order planner tracks tools by their uses, not by single items.
            if (!creditRemainders && !repeatable) {
                tools = tools(recipe, inputs, remainders, stride, width);
                repeatable = tools >= 0;
                tools = Math.max(0, tools);
            }
        } else if (customStation != null) {
            var safeInputs = inputs.stream().map(ItemStack::copy).toList();
            AutoCraftSimulation sim = customStation.simulate(player, menu, planned, safeInputs);
            if (sim == null) return null;
            output = sim.output();
            batchable = sim.batchable();
            repeatable = sim.repeatable();
            if (creditRemainders) {
                for (var remainder : sim.remainders()) credit(remainder);
            }
        } else {
            return null;
        }
        if (output.isEmpty() || output.getCount() > output.getMaxStackSize()) return null;
        return new Operation(planned, List.copyOf(inputs), output.copy(), isRoot, batchable, repeatable, tools, 1);
    }

    // The tools among the inputs. Negative if anything is left over that was not foretold.
    private static int tools(CraftingRecipe recipe, List<ItemStack> inputs, List<ItemStack> remainders, int stride, int width) {
        if (recipe.getClass() != ShapedRecipe.class && recipe.getClass() != ShapelessRecipe.class) return -1;
        int tools = 0;
        int expected = 0;
        for (int i = 0, input = 0; i < recipe.getIngredients().size(); i++) {
            if (recipe.getIngredients().get(i).isEmpty()) continue;
            ItemStack used = inputs.get(input);
            if (!BulkCraft.consumed(used)) {
                var wear = ToolWear.of(used);
                ItemStack left = remainders.get(i / stride * width + i % stride);
                if (wear == null) {
                    if (left.isEmpty() || !ItemStack.matches(left, BulkCraft.left(used))) return -1;
                    expected++;
                    input++;
                    continue;
                }
                if (left.isEmpty() ? wear.safeUses(used) > 0 : left.getCount() != 1 || !ToolWear.same(left, used)
                    || wear.certain() && left.getDamageValue() != used.getDamageValue() + wear.damage()) return -1;
                if (!left.isEmpty()) expected++;
                tools |= 1 << input;
            }
            input++;
        }
        return remainders.stream().filter(each -> !each.isEmpty()).count() == expected ? tools : -1;
    }

    private boolean finish(ServerPlayer player, Frame frame) {
        boolean isRoot = stack.size() == 1;
        ItemStack output = assembleFrame(player, frame, isRoot);
        if (output == null) return false;
        stack.pop();
        if (!stack.isEmpty()) {
            Frame parent = stack.peek();
            int slot = parent.slot();
            var hint = parent.hints.get(slot);
            if (!matches(hint, parent.ingredients.get(slot), output)) return false;
            ItemStack handoff = output.copy();
            parent.accept(handoff.split(1));
            credit(handoff);
        }
        return true;
    }
}
