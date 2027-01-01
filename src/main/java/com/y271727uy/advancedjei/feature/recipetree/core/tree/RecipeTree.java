package com.y271727uy.advancedjei.feature.recipetree.core.tree;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Analysis;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Cost;
import com.y271727uy.advancedjei.feature.recipetree.core.model.CraftStep;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Progress;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeRef;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.TreeInventory;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import net.minecraft.world.item.ItemStack;
import com.y271727uy.advancedjei.config.Config;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class RecipeTree {
    private static final String ROOT_OUTPUT_CHOICE = "root-output";
    private final RecipeSnapshot rootRecipe;
    private ItemStack rootStack;
    private boolean rootOutputExplicit;
    private final Map<String, String> resolutions = new HashMap<>();
    private final Map<String, String> inputSelections = new HashMap<>();
    private RecipeTreeNode root;
    private RecipeTreeNode.ProgressPass progressPass;
    private PlannerAmount batches = PlannerAmount.ONE;
    private boolean craftingMode;
    private Analysis cachedAnalysis;
    private List<CraftStep> cachedCraftingSteps;
    // Of the calculation in progress.
    private ToolUses toolUses;
    private record Plan(Map<String, MutableCost> costs, List<Cost> leftovers) {}
    private Plan plan;
    private TreeInventory.Revision analyzedStock;
    private boolean checkedTools;
    private RecipeTreeCycleAnalysis.Job cycleJob;
    private List<RecipeTreeCycleAnalysis.Report> cycleReports = List.of();
    private boolean cycleAnalysisPending;
    private long cycleGeneration;
    private RecipeTreeCycleAnalysis cycleGraph;
    private Map<String, Long> cycleStock;
    private final boolean manual;

    private RecipeTree(RecipeSnapshot rootRecipe, ItemStack rootStack, boolean manual) {
        this(rootRecipe, rootStack, manual, true);
    }

    private RecipeTree(RecipeSnapshot rootRecipe, ItemStack rootStack, boolean manual, boolean buildNow) {
        this.rootRecipe = rootRecipe;
        this.rootStack = TreeStacks.copyStack(rootStack);
        this.manual = manual;
        if (buildNow) {
            rebuild();
        }
    }

    public boolean manual() {
        return manual;
    }

    public List<RecipeTreeCycleAnalysis.Report> cycleReports() {
        return cycleReports;
    }

    public boolean cycleAnalysisPending() {
        return cycleAnalysisPending;
    }

    public ItemStack cycleStack(String key) {
        for (RecipeTreeNode node : chainNodes.values()) {
            if (node.ingredientKey.equals(key)) return node.stack();
        }
        return ItemStack.EMPTY;
    }

    public RecipeTreeCycleAnalysis.Report cycleReport(RecipeTreeNode node) {
        return cycleGraph == null ? null : cycleGraph.report(node, cycleReports);
    }

    /** Re-evaluate the active cycles only when the visible branches change. */
    public void updateVisibleCycles(List<RecipeTreeNode> visible) {
        if (cycleGraph == null) cycleGraph = new RecipeTreeCycleAnalysis(List.copyOf(chainNodes.values()));
        if (cycleGraph.selectVisible(visible)) invalidateCyclePlan();
        refreshCycleAnalysis();
    }

    public void cancelCycles(boolean retryOnOpen) {
        if (!cycleAnalysisPending) return;
        var stock = cycleStock;
        invalidateCyclePlan();
        // An explicit cancellation stays in effect until the inputs change.
        if (!retryOnOpen) cycleStock = stock;
    }

    public void refreshCycleAnalysis() {
        if (root == null || DirectoryRecipePlugin.getJeiRuntime() == null) return;
        if (cycleGraph == null || cycleGraph.isEmpty()) return;
        Map<String, Long> inventory = TreeInventory.playerInventoryAmounts();
        if (cycleGraph.stockMatches(inventory, cycleStock)) return;
        Map<String, Long> stock = cycleGraph.relevantStock(inventory);
        invalidateCyclePlan();
        cycleStock = stock;
        long generation = cycleGeneration;
        try {
            analyze();
            cycleJob = cycleGraph.prepare(stock).solveAsync(net.minecraft.Util.backgroundExecutor());
            cycleAnalysisPending = true;
            var minecraft = net.minecraft.client.Minecraft.getInstance();
            cycleJob.completion().whenComplete((reports, failure) -> minecraft.execute(() -> {
                if (generation != cycleGeneration) return;
                cycleReports = failure == null ? reports : List.of();
                cycleAnalysisPending = false;
                cycleJob = null;
            }));
        } catch (RuntimeException failure) {
            cycleAnalysisPending = false;
            cycleJob = null;
            com.mojang.logging.LogUtils.getLogger().warn("Unable to analyze selected recipe cycle", failure);
        }
    }

    private void invalidateCyclePlan() {
        cycleGeneration++;
        if (cycleJob != null) cycleJob.cancel();
        cycleJob = null;
        cycleReports = List.of();
        cycleAnalysisPending = false;
        cycleStock = null;
    }

    public void clearCycleAnalysis() {
        invalidateCyclePlan();
        cycleGraph = null;
    }

    public RecipeTreeNode root() {
        return root;
    }

    public PlannerAmount batches() {
        return batches;
    }

    public void setBatches(PlannerAmount batches) {
        PlannerAmount clamped = TreeAmounts.order(batches);
        if (!this.batches.equals(clamped)) {
            invalidateCyclePlan();
            this.batches = clamped;
            invalidateAnalysis();
        }
    }

    public boolean craftingMode() {
        return craftingMode;
    }

    public void setCraftingMode(boolean enabled) {
        if (craftingMode == enabled) return;
        craftingMode = enabled;
        invalidateAnalysis();
    }

    public boolean addGroupRecipe(IRecipeLayoutDrawable<?> layout) {
        return addGroupRecipe(layout, true);
    }

    public boolean addGroupRecipe(IRecipeLayoutDrawable<?> layout, boolean replaceExisting) {
        var producer = RecipeLookup.snapshot(layout).orElse(null);
        if (producer == null || !producer.canExpand() || producer.ref().key().equals(rootRecipe.ref().key())) return false;
        for (boolean alternatives : new boolean[]{false, true}) {
            for (RecipeTreeNode node : chainNodes.values()) {
                if (node == root || node.feedback != null || (alternatives && node.explicitChoice())
                        || (!replaceExisting && node.recipe != null)) continue;
                for (ItemStack candidate : alternatives ? node.alternatives : List.of(node.stack)) {
                    String key = IngredientKeys.ingredientKey(candidate);
                    if (!producer.produces(key) || key.equals(root.ingredientKey)) continue;
                    if (node.recipe != null && node.recipe.ref().key().equals(producer.ref().key())) return false;
                    if (RecipeLookup.candidates(candidate).stream().noneMatch(ref -> ref.key().equals(producer.ref().key()))) continue;
                    var oldInputs = new HashMap<>(inputSelections);
                    String oldRecipe = resolutions.put(key, producer.ref().key());
                    if (alternatives) inputSelections.put(node.choiceKey, key);
                    rebuild();
                    if (chainNodes.values().stream().anyMatch(n -> n.ingredientKey.equals(key) && n.recipe != null
                            && n.recipe.ref().key().equals(producer.ref().key()))) return true;
                    if (oldRecipe == null) resolutions.remove(key);
                    else resolutions.put(key, oldRecipe);
                    inputSelections.clear();
                    inputSelections.putAll(oldInputs);
                    rebuild();
                    return false;
                }
            }
        }
        return false;
    }

    public Optional<RecipeTree> withConsumer(IRecipeLayoutDrawable<?> layout) {
        if (!manual) return Optional.empty();
        var consumer = RecipeLookup.snapshot(layout).orElse(null);
        if (consumer == null || consumer.outputs().isEmpty() || consumer.produces(root.ingredientKey)
                || chainNodes.values().stream().anyMatch(n -> n.recipe != null
                    && n.recipe.ref().key().equals(consumer.ref().key()))) return Optional.empty();
        if (consumer.inputs().stream().flatMap(input -> input.alternatives().stream())
                .noneMatch(stack -> IngredientKeys.ingredientKey(stack).equals(root.ingredientKey))) return Optional.empty();
        RecipeTree combined = new RecipeTree(consumer, consumer.outputs().get(0), true, false);
        combined.batches = batches;
        combined.craftingMode = craftingMode;
        combined.resolutions.putAll(resolutions);
        combined.resolutions.put(root.ingredientKey, rootRecipe.ref().key());
        String rootPrefix = "root/" + consumer.ref().key() + "/";
        for (int inputIndex = 0; inputIndex < consumer.inputs().size(); inputIndex++) {
            var input = consumer.inputs().get(inputIndex);
            boolean matchesRoot = false;
            for (ItemStack stack : input.alternatives()) {
                if (IngredientKeys.ingredientKey(stack).equals(root.ingredientKey)) {
                    matchesRoot = true;
                    break;
                }
            }
            if (!matchesRoot) continue;
            String choiceKey = rootPrefix + inputIndex;
            combined.inputSelections.put(choiceKey, root.ingredientKey);
            String prefix = choiceKey + "/" + root.ingredientKey + "/";
            inputSelections.forEach((path, key) -> {
                if (path.startsWith("root/")) combined.inputSelections.put(prefix + path.substring(5), key);
            });
        }
        combined.rebuild();
        for (RecipeTreeNode input : combined.root.children) {
            if (!input.ingredientKey.equals(root.ingredientKey)) continue;
            for (RecipeTreeNode old : chainNodes.values()) {
                RecipeTreeNode moved = combined.chainNodes.get(input.path + old.path.substring(4));
                if (moved == null || (old.recipe != null && (moved.recipe == null
                        || !old.recipe.ref().key().equals(moved.recipe.ref().key())))) return Optional.empty();
            }
            return Optional.of(combined);
        }
        return Optional.empty();
    }

    public void inheritPinnedInputs(RecipeTree previous) {
        if (!manual || !rootRecipe.ref().key().equals(previous.rootRecipe.ref().key())) return;
        if (previous.rootOutputExplicit) {
            rootRecipe.outputs().stream().filter(output -> IngredientKeys.ingredientKey(output).equals(previous.root.ingredientKey))
                .findFirst().ifPresent(output -> {
                    rootStack = TreeStacks.copyStack(output);
                    rootOutputExplicit = true;
                });
        }
        inputSelections.putAll(previous.inputSelections);
        rebuild();
    }

    public boolean containsRecipe(String recipeKey) {
        return chainNodes.values().stream().anyMatch(n -> n.recipe != null && n.recipe.ref().key().equals(recipeKey));
    }

    public boolean removeGroupRecipe(String recipeKey) {
        if (rootRecipe.ref().key().equals(recipeKey)) return false;
        boolean removed = false;
        for (RecipeTreeNode node : chainNodes.values()) {
            if (node.recipe != null && node.recipe.ref().key().equals(recipeKey)) {
                resolutions.put(node.ingredientKey, "");
                removed = true;
            }
        }
        if (removed) rebuild();
        return removed;
    }

    public void resolve(String ingredientKey, RecipeRef recipe) {
        resolutions.put(ingredientKey, recipe.key());
        rebuild();
    }

    public void clearResolution(String ingredientKey) {
        resolutions.put(ingredientKey, "");
        rebuild();
    }

    public Map<String, String> recipeChoices() {
        return Map.copyOf(resolutions);
    }

    public Map<String, String> inputChoices() {
        return Map.copyOf(inputSelections);
    }

    public void restoreChoices(Map<String, String> recipes, Map<String, String> inputs, boolean explicitOutput) {
        resolutions.putAll(recipes);
        inputSelections.putAll(inputs);
        rootOutputExplicit = explicitOutput;
        if (!recipes.isEmpty() || !inputs.isEmpty() || explicitOutput) rebuild();
    }

    public void selectInput(RecipeTreeNode target, ItemStack item) {
        if (target == null || target.choiceKey.isEmpty() || item == null || item.isEmpty()) return;
        String id = IngredientKeys.ingredientKey(item);
        if (!target.alternatives.stream().map(IngredientKeys::ingredientKey).anyMatch(id::equals)) return;
        if (ROOT_OUTPUT_CHOICE.equals(target.choiceKey)) {
            rootStack = TreeStacks.copyStack(item);
            rootOutputExplicit = true;
        } else {
            inputSelections.put(target.choiceKey, id);
        }
        rebuild();
    }

    public void clearInputSelection(RecipeTreeNode target) {
        if (target == null || target.choiceKey.isEmpty()) return;
        if (ROOT_OUTPUT_CHOICE.equals(target.choiceKey)) {
            rootStack = rootRecipe.outputs().stream().findFirst().map(TreeStacks::copyStack).orElse(ItemStack.EMPTY);
            rootOutputExplicit = false;
        } else {
            inputSelections.remove(target.choiceKey);
        }
        rebuild();
    }

    public void rebuild() {
        clearCycleAnalysis();
        invalidateAnalysis();
        root = new RecipeTreeNode(
            rootStack,
            rootRecipe,
            rootRecipe.outputs(),
            ROOT_OUTPUT_CHOICE,
            "root",
            List.of(),
            rootOutputExplicit
        );
        expansion = new RecipeTreeExpander(resolutions, inputSelections, manual).expand(root);
        // Preserve the user's folds only for branches still at the same input path.
        if (!chainNodes.isEmpty()) restoreFolds(root);
        chainNodes.clear();
        progressPass = new RecipeTreeNode.ProgressPass();
        indexChainNodes(root);
    }

    private void restoreFolds(RecipeTreeNode node) {
        RecipeTreeNode old = chainNodes.get(node.path);
        if (old != null && !old.expanded && !old.children.isEmpty() && !node.children.isEmpty()
            && old.recipe.ref().key().equals(node.recipe.ref().key())) node.setExpanded(false);
        if (old != null) node.showIdle = old.showIdle;
        for (var child : node.children) restoreFolds(child);
    }

    public enum BranchAction { FOLD_COMPLETE, SHOW_MISSING, EXPAND_ALL }

    public void changeBranches(BranchAction action) {
        if (action == BranchAction.EXPAND_ALL) {
            for (var node : chainNodes.values()) {
                if (node.children.isEmpty()) continue;
                node.setExpanded(true);
                node.showIdle = true;
            }
            return;
        }
        if (action == BranchAction.FOLD_COMPLETE) chainNodes.values().forEach(node -> node.showIdle = false);
        analyze();
        // Preview trees must not be added to bookmarks just to inspect stock.
        if (craftingMode) {
            changeBranches(root, action);
            return;
        }
        try {
            progressPass.begin(true);
            toolUses = new ToolUses();
            calculateProgress(root, batches.multiply(rootStack.getCount()), TreeInventory.inventorySnapshot(),
                new LinkedHashMap<>());
            changeBranches(root, action);
        } finally {
            progressPass.begin(false);
            checkedTools = false;
        }
    }

    private static boolean changeBranches(RecipeTreeNode node, BranchAction action) {
        if (action == BranchAction.SHOW_MISSING && node.progress() == Progress.COMPLETED) return false;
        if (node.children.isEmpty()) return node.remaining().signum() > 0;
        boolean missing = false;
        // Visit all siblings even after the first missing input.
        for (var child : node.children) missing |= changeBranches(child, action);
        if (action == BranchAction.FOLD_COMPLETE && node.progress() == Progress.COMPLETED) node.setExpanded(false);
        if (action == BranchAction.SHOW_MISSING && missing) node.setExpanded(true);
        return missing;
    }

    public int nodeCount() {
        return chainNodes.size();
    }

    public PlannerAmount idealBatch() {
        return prepareIdealBatch().solve(() -> false);
    }

    public IdealBatch prepareIdealBatch() {
        List<IdealBatch.Step> steps = new ArrayList<>();
        collectBatchSteps(root, -1, steps);
        return new IdealBatch(steps);
    }

    private static void collectBatchSteps(RecipeTreeNode node, int parent, List<IdealBatch.Step> steps) {
        if (node == null || node.recipe == null || node.children.isEmpty()) return;
        int index = steps.size();
        boolean template = node.duplicatesTemplate();
        long output = template ? 1L : Math.max(1L, node.recipe.outputAmount(node.ingredientKey));
        steps.add(new IdealBatch.Step(node.recipe.ref().key() + "|" + node.ingredientKey,
            parent, Math.max(1, node.stack.getCount()), output));
        for (var child : node.children) {
            if (ToolUses.wear(node.recipe, child.stack) != null) continue;
            if (template && child.ingredientKey.equals(node.ingredientKey)) continue;
            collectBatchSteps(child, index, steps);
        }
    }

    // Planned quantities and surplus depend on the selected tree and batches,
    // never on the inventory used by calculateProgress.
    private Plan buildPlan(PlannerAmount rootUnits) {
        resetAmounts(root);
        Map<String, MutableCost> totals = new LinkedHashMap<>();
        Map<String, MutableCost> remainders = new LinkedHashMap<>();
        toolUses = new ToolUses();
        calculatePlan(root, rootUnits, totals, remainders);
        List<Cost> leftovers = new ArrayList<>(remainders.size());
        for (MutableCost cost : remainders.values()) {
            if (cost.amount.signum() > 0) {
                leftovers.add(new Cost(cost.stack, cost.alternatives, cost.amount, 0, PlannerAmount.ZERO));
            }
        }
        return new Plan(totals, List.copyOf(leftovers));
    }

    public Analysis analyze() {
        TreeInventory.Revision stock = craftingMode ? TreeInventory.revision() : null;
        if (cachedAnalysis != null && (stock == null || stock.matches(analyzedStock, checkedTools))) {
            return cachedAnalysis;
        }
        PlannerAmount rootUnits = batches.multiply(rootStack.getCount());
        if (plan == null) plan = buildPlan(rootUnits);
        progressPass.begin(craftingMode);
        checkedTools = false;
        Map<String, MutableCost> missingCosts = new LinkedHashMap<>();
        Map<String, Long> inventoryAmounts = Map.of();
        if (craftingMode) {
            inventoryAmounts = TreeInventory.inventoryAmounts();
            toolUses = new ToolUses();
            calculateProgress(root, rootUnits, TreeInventory.inventorySnapshot(), missingCosts);
        }

        List<Cost> costs = new ArrayList<>(plan.costs().size());
        for (Map.Entry<String, MutableCost> entry : plan.costs().entrySet()) {
            MutableCost total = entry.getValue();
            MutableCost missingCost = craftingMode ? missingCosts.get(entry.getKey()) : null;
            PlannerAmount missing = craftingMode ? (missingCost == null ? PlannerAmount.ZERO : missingCost.amount) : total.amount;
            long supplied = !craftingMode ? 0L
                : FluidRecipeIntegration.fluidKey(total.stack).isPresent()
                    ? inventoryAmounts.getOrDefault(IngredientKeys.ingredientKey(total.stack), 0L)
                    : TreeInventory.inventoryAmount(total.alternatives, inventoryAmounts);
            costs.add(new Cost(total.stack, total.alternatives, total.amount, supplied, missing));
        }

        cachedAnalysis = new Analysis(List.copyOf(costs), plan.leftovers());
        analyzedStock = stock;
        cachedCraftingSteps = null;
        return cachedAnalysis;
    }

    /** The part of each entry in {@link Analysis#costs} that only goes into tools which are in stock already. */
    public List<PlannerAmount> toolCosts() {
        analyze();
        Map<String, MutableCost> covered = new LinkedHashMap<>();
        collectToolCosts(root, false, covered);
        List<PlannerAmount> amounts = new ArrayList<>(plan.costs().size());
        for (String key : plan.costs().keySet()) {
            var cost = covered.get(key);
            amounts.add(cost == null ? PlannerAmount.ZERO : cost.amount);
        }
        return amounts;
    }

    private static void collectToolCosts(RecipeTreeNode node, boolean covered, Map<String, MutableCost> costs) {
        covered |= node.toolCovered();
        if (covered) CostLedger.addCost(costs, node, node.cost);
        for (var child : node.children) collectToolCosts(child, covered, costs);
    }

    public List<CraftStep> craftingSteps() {
        analyze();
        if (cachedCraftingSteps == null) {
            var grouped = new LinkedHashMap<StepKey, StepTotals>();
            collectCraftSteps(root, grouped);
            cachedCraftingSteps = grouped.values().stream().map(StepTotals::finish).toList();
        }
        return cachedCraftingSteps;
    }

    public Optional<CraftStep> directTransferStep(RecipeTreeNode node) {
        if (node == null || node.recipe == null) {
            return Optional.empty();
        }
        analyze();
        return Optional.of(createCraftStep(node, PlannerAmount.ONE));
    }

    public RecipeTree requestFor(CraftStep target) {
        if (target == null || target.nodePaths().isEmpty()) return null;
        RecipeTreeNode selected = chainNodes.get(target.nodePaths().get(0));
        if (selected == null || selected.recipe == null || !selected.recipe.ref().key().equals(target.recipe().key())) {
            return null;
        }
        TreeInventory.refreshInventory();
        return new RecipeTree(this, selected);
    }

    private RecipeTree(RecipeTree source, RecipeTreeNode selected) {
        rootRecipe = selected.recipe;
        rootStack = TreeStacks.copyStack(selected.stack);
        rootOutputExplicit = true;
        manual = source.manual;
        resolutions.putAll(source.resolutions);
        String prefix = selected.path + "/";
        source.inputSelections.forEach((path, key) -> {
            if (path.startsWith(prefix)) inputSelections.put("root/" + path.substring(prefix.length()), key);
        });
        rebuild();
    }

    private void invalidateAnalysis() {
        plan = null;
        cachedAnalysis = null;
        cachedCraftingSteps = null;
    }

    public static long analysisGameTime() {
        var level = net.minecraft.client.Minecraft.getInstance().level;
        return level == null ? Long.MIN_VALUE : System.nanoTime() / 50_000_000L;
    }

    private void calculatePlan(
        RecipeTreeNode node,
        PlannerAmount desired,
        Map<String, MutableCost> costs,
        Map<String, MutableCost> remainders
    ) {
        node.amount = desired;
        PlannerAmount remaining = CostLedger.consumeForNode(remainders, node, desired);
        RecipeSnapshot recipe = node.recipe;
        if (remaining.signum() <= 0) {
            node.crafts = PlannerAmount.ZERO;
            return;
        }
        if (recipe == null || node.children.isEmpty()) {
            node.cost = remaining;
            CostLedger.addCost(costs, node, remaining);
            return;
        }

        if (node.duplicatesTemplate()) {
            node.crafts = remaining.subtract(1);
            for (RecipeTreeNode child : node.children) {
                PlannerAmount count = child.ingredientKey.equals(node.ingredientKey) ? PlannerAmount.ONE
                    : node.crafts.multiply(child.stack.getCount());
                if (count.signum() > 0) calculatePlan(child, count, costs, remainders);
            }
            return;
        }
        long outputAmount = recipe.outputAmount(node.ingredientKey);
        PlannerAmount crafts = remaining.ceilDiv(PlannerAmount.of(Math.max(1, outputAmount)));
        node.crafts = crafts;
        for (RecipeTreeNode child : node.children) {
            var wear = ToolUses.wear(recipe, child.stack);
            if (wear == null) {
                calculatePlan(child, crafts.multiply(child.stack.getCount()), costs, remainders);
                continue;
            }
            calculatePlan(child, toolUses.take(wear, child, crafts, stock -> {}), costs, remainders);
            // One that another step already asked for is still in use here.
            child.amount = child.amount.max(PlannerAmount.of(child.stack.getCount()));
        }

        PlannerAmount surplus = crafts.multiply(outputAmount).subtract(remaining);
        CostLedger.addPlanRemainder(remainders, node.stack, surplus);
        for (ItemStack output : recipe.outputsFor(node.ingredientKey)) {
            if (!IngredientKeys.ingredientKey(output).equals(node.ingredientKey)) {
                CostLedger.addPlanRemainder(remainders, output, crafts.multiply(output.getCount()));
            }
        }
    }

    private void calculateProgress(
        RecipeTreeNode node,
        PlannerAmount desired,
        Map<String, MutableCost> available,
        Map<String, MutableCost> missingCosts
    ) {
        PlannerAmount remaining = CostLedger.consumeForNode(available, node, desired);
        if (remaining.signum() <= 0) return;
        boolean supplied = desired.compareTo(remaining) > 0;
        Progress state = supplied ? Progress.PARTIAL : Progress.UNSTARTED;
        node.recordProgress(remaining, state);
        RecipeSnapshot recipe = node.recipe;
        if (recipe == null || node.children.isEmpty()) {
            CostLedger.addCost(missingCosts, node, remaining);
            return;
        }

        if (node.duplicatesTemplate()) {
            PlannerAmount copies = supplied ? remaining : remaining.subtract(1);
            node.recordProgress(copies, state);
            for (RecipeTreeNode child : node.children) {
                PlannerAmount count = child.ingredientKey.equals(node.ingredientKey) ? (supplied ? PlannerAmount.ZERO : PlannerAmount.ONE)
                    : copies.multiply(child.stack.getCount());
                if (!count.isZero()) calculateProgress(child, count, available, missingCosts);
            }
            return;
        }
        PlannerAmount crafts = remaining.ceilDiv(PlannerAmount.of(Math.max(1, recipe.outputAmount(node.ingredientKey))));
        boolean childProgress = false;
        for (RecipeTreeNode child : node.children) {
            var wear = ToolUses.wear(recipe, child.stack);
            if (wear == null) {
                calculateProgress(child, crafts.multiply(child.stack.getCount()), available, missingCosts);
            } else {
                checkedTools = true;
                PlannerAmount tools = toolUses.take(wear, child, crafts, found -> takeTools(child, available, found));
                if (!tools.isZero()) calculateProgress(child, tools, available, missingCosts);
            }
            childProgress |= child.progress() != Progress.UNSTARTED;
        }
        if (node.progress() == Progress.UNSTARTED && childProgress) {
            node.recordProgress(remaining, Progress.PARTIAL);
        }
        for (ItemStack output : recipe.outputsFor(node.ingredientKey)) {
            PlannerAmount produced = crafts.multiply(output.getCount());
            CostLedger.addSupply(available, output, produced);
        }
        // Consume the requested product once, not once per matching output slot.
        if (FluidRecipeIntegration.fluidKey(node.stack).isPresent()) {
            CostLedger.consumeFluid(available, node.ingredientKey, TreeStacks.mapAmount(node.stack, remaining));
        } else {
            CostLedger.consumeItem(available, node.ingredientKey, remaining);
        }
    }

    // From here on these tools are counted by their uses, so they must not be handed out as items as well.
    private static void takeTools(RecipeTreeNode node, Map<String, MutableCost> available,
                                  java.util.function.Consumer<ItemStack> found) {
        Set<String> keys = new java.util.HashSet<>(node.explicitChoice ? List.of(node.ingredientKey) : node.alternativeKeys());
        keys.add(node.ingredientKey);
        keys.removeIf(key -> !available.containsKey(key));
        if (keys.isEmpty()) return;
        TreeInventory.forEachStack(stack -> {
            if (keys.contains(IngredientKeys.ingredientKey(stack))) found.accept(stack);
        });
        keys.forEach(available::remove);
    }

    private final Map<String, RecipeTreeNode> chainNodes = new LinkedHashMap<>();

    private void indexChainNodes(RecipeTreeNode node) {
        node.pass = progressPass;
        chainNodes.put(node.path, node);
        node.children.forEach(this::indexChainNodes);
    }

    public long outputPerCraft(CraftStep step) {
        RecipeTreeNode node = chainNodes.get(step.nodePaths().get(0));
        return node.recipe.outputAmount(node.ingredientKey);
    }

    public List<Cost> chainInputs(CraftStep step, boolean linked) {
        Map<String, MutableCost> inputs = new LinkedHashMap<>();
        for (String path : step.nodePaths()) {
            for (RecipeTreeNode child : chainNodes.get(path).children) {
                CostLedger.addCost(inputs, child, linked ? child.amount : PlannerAmount.of(child.stack.getCount()));
            }
            if (!linked) break;
        }
        return inputs.values().stream()
            .map(input -> new Cost(input.stack, input.alternatives, input.amount, 0, PlannerAmount.ZERO))
            .toList();
    }

    private record StepKey(String recipeId, String output, List<String> inputs) {}

    private void collectCraftSteps(RecipeTreeNode entry, Map<StepKey, StepTotals> grouped) {
        if (entry.recipe != null && entry.crafts.signum() > 0) {
            var key = new StepKey(entry.recipe.ref().key(), entry.ingredientKey, selectedInputsFor(entry));
            grouped.computeIfAbsent(key, ignored -> new StepTotals(entry, key)).include(entry);
        }
        entry.children.forEach(child -> collectCraftSteps(child, grouped));
    }

    private static List<String> selectedInputsFor(RecipeTreeNode entry) {
        var slots = new String[entry.recipe.inputSlotCount()];
        java.util.Arrays.fill(slots, "");
        for (var input : entry.children) {
            if (input.explicitChoice) {
                for (int position : input.inputSlotIndexes) {
                    if (position >= 0 && position < slots.length) slots[position] = input.ingredientKey;
                }
            }
        }
        return List.of(slots);
    }

    private static List<ItemStack> optionsFor(RecipeTreeNode entry) {
        return entry.explicitChoice ? List.of(entry.stack) : entry.alternatives;
    }

    private CraftStep createCraftStep(RecipeTreeNode entry, PlannerAmount count) {
        return new CraftStep(entry.recipe.ref(), entry.stack, optionsFor(entry), selectedInputsFor(entry),
            count, entry.remaining(), entry.amount, entry.progress(), List.of(entry.path));
    }

    private ExpansionBudget expansion;

    public boolean refreshLimits() {
        if (expansion != null && expansion.maxDepth == Config.TREE_MAX_DEPTH.get()
            && expansion.maxNodes == Config.TREE_MAX_NODES.get()) return false;
        rebuild();
        return true;
    }

    public int depthCutoff() {
        return expansion.depthLimited() ? expansion.maxDepth : 0;
    }

    public int nodeCutoff() {
        return expansion.nodeLimited() ? expansion.maxNodes : 0;
    }

    private static final class StepTotals {
        final RecipeTreeNode first;
        final StepKey key;
        final Map<String, ItemStack> options = new LinkedHashMap<>();
        final List<String> paths = new ArrayList<>();
        Progress status;
        PlannerAmount runs = PlannerAmount.ZERO;
        PlannerAmount missing = PlannerAmount.ZERO;
        PlannerAmount required = PlannerAmount.ZERO;

        StepTotals(RecipeTreeNode first, StepKey key) {
            this.first = first;
            this.key = key;
            status = first.progress();
        }

        void include(RecipeTreeNode entry) {
            var left = entry.remaining();
            var count = entry.crafts;
            if (left.signum() > 0) {
                long yield = entry.duplicatesTemplate() ? 1 : Math.max(1, entry.recipe.outputAmount(entry.ingredientKey));
                count = left.ceilDiv(PlannerAmount.of(yield));
            }
            runs = runs.add(count);
            missing = missing.add(left);
            required = required.add(entry.amount);
            if (entry.progress() != status) status = Progress.PARTIAL;
            paths.add(entry.path);
            optionsFor(entry).forEach(item -> options.putIfAbsent(IngredientKeys.ingredientKey(item), item));
        }

        CraftStep finish() {
            return new CraftStep(first.recipe.ref(), first.stack, List.copyOf(options.values()), key.inputs,
                runs, missing, required, status, paths);
        }
    }

    public static Optional<RecipeTree> build(IRecipeLayoutDrawable<?> rootLayout) {
        return build(rootLayout, null);
    }

    public static Optional<RecipeTree> build(IRecipeLayoutDrawable<?> rootLayout, ItemStack selectedOutput) {
        return build(rootLayout, selectedOutput, false);
    }

    public static Optional<RecipeTree> buildManual(IRecipeLayoutDrawable<?> layout, ItemStack output) {
        return build(layout, output, true);
    }

    private static Optional<RecipeTree> build(IRecipeLayoutDrawable<?> layout, ItemStack selected, boolean manual) {
        String id = selected == null || selected.isEmpty() ? null : IngredientKeys.ingredientKey(selected);
        return RecipeLookup.snapshot(layout).flatMap(data -> outputFor(data, id)
            .map(item -> new RecipeTree(data, item, manual)));
    }

    private static Optional<ItemStack> outputFor(RecipeSnapshot data, String id) {
        return data.outputs().stream().filter(item -> id == null || id.equals(IngredientKeys.ingredientKey(item)))
            .findFirst();
    }

    public static Optional<RecipeTree> restore(
        RecipeRef rootRef,
        String outputKey,
        int outputCount,
        PlannerAmount batches,
        boolean craftingMode
    ) {
        return restore(rootRef, outputKey, outputCount, batches, craftingMode, false);
    }

    public static Optional<RecipeTree> restore(RecipeRef rootRef, String outputKey, int outputCount,
                                  PlannerAmount batches, boolean craftingMode, boolean manual) {
        return restore(rootRef, outputKey, outputCount, batches, craftingMode, manual, null, null, false);
    }

    public static Optional<RecipeTree> restore(
        RecipeRef rootRef,
        String outputKey,
        int outputCount,
        PlannerAmount batches,
        boolean craftingMode,
        boolean manual,
        Map<String, String> restoredResolutions,
        Map<String, String> restoredInputs,
        boolean explicitOutput
    ) {
        var data = RecipeLookup.snapshot(rootRef);
        if (data == null || data.outputs().isEmpty()) return Optional.empty();
        var item = outputFor(data, outputKey).orElseGet(() -> data.outputs().get(0));
        var output = TreeStacks.copyStack(item);
        if (outputCount > 0) output.setCount(Math.min(outputCount, output.getMaxStackSize()));

        var tree = new RecipeTree(data, output, manual, false);
        tree.batches = TreeAmounts.order(batches);
        tree.craftingMode = craftingMode;
        if (restoredResolutions != null) tree.resolutions.putAll(restoredResolutions);
        if (restoredInputs != null) tree.inputSelections.putAll(restoredInputs);
        tree.rootOutputExplicit = explicitOutput && data.outputs().size() > 1;
        tree.rebuild();
        return Optional.of(tree);
    }

    private static void resetAmounts(RecipeTreeNode node) {
        node.amount = PlannerAmount.ZERO;
        node.crafts = PlannerAmount.ZERO;
        node.cost = PlannerAmount.ZERO;
        for (RecipeTreeNode child : node.children) resetAmounts(child);
    }
}
