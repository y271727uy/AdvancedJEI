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
import com.y271727uy.advancedjei.feature.recipetree.core.supply.CandidateSupply;
import com.y271727uy.advancedjei.feature.bookmark.NativeBookmarks;
import com.y271727uy.advancedjei.feature.recipetree.core.FrameQueue;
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
    private AnalysisJob analysisJob;
    private BranchAction requestedBranches;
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

    RecipeTree(RecipeSnapshot rootRecipe, RecipeTreeNode root) {
        this.rootRecipe = rootRecipe;
        this.rootStack = TreeStacks.copyStack(root.stack);
        this.manual = true;
        this.root = root;
        this.progressPass = new RecipeTreeNode.ProgressPass();
        indexChainNodes(root);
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
        if (cycleGraph == null || cycleGraph.isEmpty() || cachedAnalysis == null) return;
        Map<String, Long> inventory = TreeInventory.playerInventoryAmounts();
        if (cycleGraph.stockMatches(inventory, cycleStock)) return;
        Map<String, Long> stock = cycleGraph.relevantStock(inventory);
        invalidateCyclePlan();
        cycleStock = stock;
        long generation = cycleGeneration;
        try {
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

    public Opening attachment(RecipeSnapshot recipe) {
        var job = producerEdit(recipe, true);
        return job == null ? consumerEdit(recipe) : job;
    }

    public Opening producerEdit(RecipeSnapshot producer, boolean replaceExisting) {
        if (producer == null || !producer.canExpand() || producer.ref().key().equals(rootRecipe.ref().key())) return null;
        for (boolean alternatives : new boolean[]{false, true}) {
            for (RecipeTreeNode node : chainNodes.values()) {
                if (node == root || node.feedback != null || (alternatives && node.explicitChoice())
                        || (!replaceExisting && node.recipe != null)) continue;
                for (ItemStack candidate : alternatives ? node.alternatives : List.of(node.stack)) {
                    String key = IngredientKeys.ingredientKey(candidate);
                    if (!producer.produces(key) || key.equals(root.ingredientKey)) continue;
                    if (node.recipe != null && node.recipe.ref().key().equals(producer.ref().key())) return null;
                    // The pinned branch performs the incremental JEI lookup. Validate the actual
                    // producer on the finished draft before allowing the edit to commit.
                    var job = edit();
                    job.tree.resolutions.put(key, producer.ref().key());
                    if (alternatives) job.tree.inputSelections.put(node.choiceKey, key);
                    job.validate = result -> result.chainNodes.values().stream().anyMatch(n ->
                        n.ingredientKey.equals(key) && n.recipe != null && n.recipe.ref().key().equals(producer.ref().key()));
                    return job;
                }
            }
        }
        return null;
    }

    private Opening consumerEdit(RecipeSnapshot consumer) {
        if (!manual || consumer == null || consumer.outputs().isEmpty() || consumer.produces(root.ingredientKey)
                || containsRecipe(consumer.ref().key())) return null;
        if (consumer.inputs().stream().flatMap(input -> input.alternatives().stream())
                .noneMatch(stack -> IngredientKeys.ingredientKey(stack).equals(root.ingredientKey))) return null;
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
        var job = new Opening(combined);
        job.validate = this::preservesBranches;
        return job;
    }

    private boolean preservesBranches(RecipeTree combined) {
        for (RecipeTreeNode input : combined.root.children) {
            if (!input.ingredientKey.equals(root.ingredientKey)) continue;
            for (RecipeTreeNode old : chainNodes.values()) {
                RecipeTreeNode moved = combined.chainNodes.get(input.path + old.path.substring(4));
                if (moved == null || (old.recipe != null && (moved.recipe == null
                        || !old.recipe.ref().key().equals(moved.recipe.ref().key())))) return false;
            }
            return true;
        }
        return false;
    }

    private void inheritPinnedInputs(RecipeTree previous) {
        if (!manual || !rootRecipe.ref().key().equals(previous.rootRecipe.ref().key())) return;
        if (previous.rootOutputExplicit) {
            rootRecipe.outputs().stream().filter(output -> IngredientKeys.ingredientKey(output).equals(previous.root.ingredientKey))
                .findFirst().ifPresent(output -> {
                    rootStack = TreeStacks.copyStack(output);
                    rootOutputExplicit = true;
                });
        }
        inputSelections.putAll(previous.inputSelections);
    }

    public boolean containsRecipe(String recipeKey) {
        return chainNodes.values().stream().anyMatch(n -> n.recipe != null && n.recipe.ref().key().equals(recipeKey));
    }

    public Opening edit() {
        var copy = new RecipeTree(rootRecipe, rootStack, manual, false);
        copy.resolutions.putAll(resolutions);
        copy.inputSelections.putAll(inputSelections);
        copy.rootOutputExplicit = rootOutputExplicit;
        return new Opening(copy);
    }

    // Keep the live tree identity, folds, batch count and crafting mode. The draft stays private until complete.
    public boolean adopt(RecipeTree result) {
        if (result.rootRecipe != rootRecipe || result == this) return false;
        clearCycleAnalysis();
        invalidateAnalysis();
        rootStack = result.rootStack;
        rootOutputExplicit = result.rootOutputExplicit;
        resolutions.clear();
        resolutions.putAll(result.resolutions);
        inputSelections.clear();
        inputSelections.putAll(result.inputSelections);
        root = result.root;
        restoreFolds(root);
        expansion = result.expansion;
        progressPass = result.progressPass;
        chainNodes.clear();
        chainNodes.putAll(result.chainNodes);
        return true;
    }

    public Opening removeRecipe(String recipeKey) {
        if (rootRecipe.ref().key().equals(recipeKey)) return null;
        var job = edit();
        boolean removed = false;
        for (RecipeTreeNode node : chainNodes.values()) {
            if (node.recipe != null && node.recipe.ref().key().equals(recipeKey)) {
                job.tree.resolutions.put(node.ingredientKey, "");
                removed = true;
            }
        }
        return removed ? job : null;
    }

    public Opening resolution(String ingredientKey, String recipeKey) {
        var job = edit();
        job.tree.resolutions.put(ingredientKey, recipeKey);
        return job;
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

    public Opening inputEdit(RecipeTreeNode target, ItemStack item) {
        if (target == null || target.choiceKey.isEmpty()) return null;
        var job = edit();
        if (ROOT_OUTPUT_CHOICE.equals(target.choiceKey)) {
            var output = item == null ? rootRecipe.outputs().get(0) : item;
            job.tree.rootStack = TreeStacks.copyStack(output);
            job.tree.rootOutputExplicit = item != null;
        } else if (item == null) {
            job.tree.inputSelections.remove(target.choiceKey);
        } else {
            job.tree.inputSelections.put(target.choiceKey, IngredientKeys.ingredientKey(item));
        }
        return job;
    }

    public void rebuild() {
        clearCycleAnalysis();
        invalidateAnalysis();
        resetRoot();
        finishExpansion(new RecipeTreeExpander(resolutions, inputSelections, manual).expand(root));
    }

    private void resetRoot() {
        root = new RecipeTreeNode(
            rootStack,
            rootRecipe,
            rootRecipe.outputs(),
            ROOT_OUTPUT_CHOICE,
            "root",
            List.of(),
            rootOutputExplicit
        );
    }

    private void finishExpansion(ExpansionBudget result) {
        expansion = result;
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
        requestedBranches = action;
        analysisJob = null;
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

    private record Visit(PlannerAmount remaining, Progress state) {}

    private static final class Planned {
        PlannerAmount amount = PlannerAmount.ZERO;
        PlannerAmount crafts = PlannerAmount.ZERO;
        PlannerAmount cost = PlannerAmount.ZERO;
    }

    /** A continuation for depth-first ledger operations. Siblings must see all of the preceding
     * subtree's surplus and tool usage. Keep plan and progress private until the entire pass finishes. */
    private final class AnalysisJob {
        final PlannerAmount units = batches.multiply(rootStack.getCount());
        final boolean inventory = craftingMode || requestedBranches != null;
        final java.util.ArrayDeque<Runnable> work = new java.util.ArrayDeque<>();
        final Map<String, MutableCost> totals = new LinkedHashMap<>();
        final Map<String, MutableCost> surplus = new LinkedHashMap<>();
        final Map<String, MutableCost> missing = new LinkedHashMap<>();
        final Map<RecipeTreeNode, Planned> planned = new java.util.IdentityHashMap<>();
        final Map<RecipeTreeNode, Visit> visits = new java.util.IdentityHashMap<>();
        final List<Cost> leftovers = new ArrayList<>();
        final List<Cost> costs = new ArrayList<>();
        final ToolUses planTools = new ToolUses();
        final ToolUses stockTools = new ToolUses();
        Plan nextPlan;
        TreeInventory.Snapshot stock;
        boolean tools;

        AnalysisJob(java.util.function.Supplier<TreeInventory.Snapshot> stockSource) {
            if (plan == null) {
                work.add(() -> calculatePlan(root, units));
                work.add(() -> each(surplus.values(), cost -> {
                    if (cost.amount.signum() > 0) leftovers.add(new Cost(cost.stack, cost.alternatives,
                        cost.amount, 0, PlannerAmount.ZERO));
                }));
                work.add(() -> nextPlan = new Plan(totals, List.copyOf(leftovers)));
            }
            if (inventory) {
                work.add(() -> {
                    stock = stockSource.get();
                    copyStock();
                });
                work.add(() -> calculateProgress(root, units));
            }
            work.add(() -> each((nextPlan != null ? nextPlan : plan).costs().entrySet(), this::cost));
        }

        private Planned planned(RecipeTreeNode node) {
            return planned.computeIfAbsent(node, ignored -> new Planned());
        }

        void copyStock() {
            if (stock.copyNext()) work.push(this::copyStock);
        }

        <T> void each(Iterable<T> values, java.util.function.Consumer<T> action) {
            var iterator = values.iterator();
            work.push(new Runnable() {
                public void run() {
                    if (!iterator.hasNext()) return;
                    work.push(this);
                    action.accept(iterator.next());
                }
            });
        }

        void cost(Map.Entry<String, MutableCost> entry) {
            MutableCost total = entry.getValue();
            MutableCost lack = missing.get(entry.getKey());
            PlannerAmount needed = !craftingMode ? total.amount : lack == null ? PlannerAmount.ZERO : lack.amount;
            long supplied = !craftingMode ? 0L : FluidRecipeIntegration.fluidKey(total.stack).isPresent()
                ? stock.totals().getOrDefault(IngredientKeys.ingredientKey(total.stack), 0L)
                : TreeInventory.inventoryAmount(total.alternatives, stock.totals());
            costs.add(new Cost(total.stack, total.alternatives, total.amount, supplied, needed));
        }

        void calculatePlan(RecipeTreeNode node, PlannerAmount desired) {
            var slot = planned(node);
            slot.amount = desired;
            var remaining = CostLedger.consumeForNode(surplus, node, desired);
            if (remaining.signum() <= 0) return;
            var recipe = node.recipe;
            if (recipe == null || node.children.isEmpty()) {
                slot.cost = remaining;
                CostLedger.addCost(totals, node, remaining);
                return;
            }
            if (node.duplicatesTemplate()) {
                slot.crafts = remaining.subtract(1);
                each(node.children, child -> {
                    var count = child.ingredientKey.equals(node.ingredientKey) ? PlannerAmount.ONE
                        : slot.crafts.multiply(child.stack.getCount());
                    if (count.signum() > 0) calculatePlan(child, count);
                });
                return;
            }
            long yield = recipe.outputAmount(node.ingredientKey);
            var crafts = remaining.ceilDiv(PlannerAmount.of(Math.max(1, yield)));
            slot.crafts = crafts;
            work.push(() -> {
                CostLedger.addPlanRemainder(surplus, node.stack, crafts.multiply(yield).subtract(remaining));
                each(recipe.outputsFor(node.ingredientKey), output -> {
                    if (!IngredientKeys.ingredientKey(output).equals(node.ingredientKey)) {
                        CostLedger.addPlanRemainder(surplus, output, crafts.multiply(output.getCount()));
                    }
                });
            });
            each(node.children, child -> {
                var wear = ToolUses.wear(recipe, child.stack);
                if (wear == null) {
                    calculatePlan(child, crafts.multiply(child.stack.getCount()));
                } else {
                    work.push(() -> {
                        var childSlot = planned(child);
                        childSlot.amount = childSlot.amount.max(PlannerAmount.of(child.stack.getCount()));
                    });
                    calculatePlan(child, planTools.take(wear, child, crafts, unused -> {}));
                }
            });
        }

        void calculateProgress(RecipeTreeNode node, PlannerAmount desired) {
            var available = stock.available();
            var remaining = CostLedger.consumeForNode(available, node, desired);
            if (remaining.signum() <= 0) return;
            boolean supplied = desired.compareTo(remaining) > 0;
            Progress state = supplied ? Progress.PARTIAL : Progress.UNSTARTED;
            visits.put(node, new Visit(remaining, state));
            var recipe = node.recipe;
            if (recipe == null || node.children.isEmpty()) {
                CostLedger.addCost(missing, node, remaining);
                return;
            }
            if (node.duplicatesTemplate()) {
                var copies = supplied ? remaining : remaining.subtract(1);
                visits.put(node, new Visit(copies, state));
                each(node.children, child -> {
                    var count = child.ingredientKey.equals(node.ingredientKey)
                        ? (supplied ? PlannerAmount.ZERO : PlannerAmount.ONE) : copies.multiply(child.stack.getCount());
                    if (!count.isZero()) calculateProgress(child, count);
                });
                return;
            }
            var crafts = remaining.ceilDiv(PlannerAmount.of(Math.max(1, recipe.outputAmount(node.ingredientKey))));
            work.push(() -> {
                // Consume the requested product once, after crediting every output slot.
                if (FluidRecipeIntegration.fluidKey(node.stack).isPresent()) {
                    CostLedger.consumeFluid(available, node.ingredientKey, TreeStacks.mapAmount(node.stack, remaining));
                } else CostLedger.consumeItem(available, node.ingredientKey, remaining);
            });
            work.push(() -> each(recipe.outputsFor(node.ingredientKey),
                output -> CostLedger.addSupply(available, output, crafts.multiply(output.getCount()))));
            each(node.children, child -> {
                if (!supplied) work.push(() -> {
                    Visit visit = visits.get(child);
                    if (visit == null || visit.state != Progress.UNSTARTED)
                        visits.put(node, new Visit(remaining, Progress.PARTIAL));
                });
                var wear = ToolUses.wear(recipe, child.stack);
                if (wear == null) calculateProgress(child, crafts.multiply(child.stack.getCount()));
                else {
                    tools = true;
                    var count = stockTools.take(wear, child, crafts,
                        found -> takeTools(child, available, stock.tools(), found));
                    if (!count.isZero()) calculateProgress(child, count);
                }
            });
        }

        boolean advance(long deadline, int stepLimit) {
            int quota = stepLimit;
            while (!work.isEmpty()) {
                if (quota-- == 0 || System.nanoTime() >= deadline) return false;
                work.pop().run();
            }
            if (nextPlan != null) {
                plan = nextPlan;
                for (var node : chainNodes.values()) {
                    var slot = planned.get(node);
                    if (slot == null) {
                        node.amount = PlannerAmount.ZERO;
                        node.crafts = PlannerAmount.ZERO;
                        node.cost = PlannerAmount.ZERO;
                    } else {
                        node.amount = slot.amount;
                        node.crafts = slot.crafts;
                        node.cost = slot.cost;
                    }
                }
            }
            progressPass.begin(inventory);
            visits.forEach((node, visit) -> node.recordProgress(visit.remaining, visit.state));
            if (requestedBranches != null) {
                changeBranches(root, requestedBranches);
                requestedBranches = null;
                if (!craftingMode) progressPass.begin(false);
            }
            checkedTools = craftingMode && tools;
            analyzedStock = craftingMode ? stock.revision() : null;
            cachedAnalysis = new Analysis(List.copyOf(costs), plan.leftovers());
            cachedCraftingSteps = null;
            return true;
        }
    }

    public boolean analysisCurrent() {
        return requestedBranches == null && cachedAnalysis != null
            && (!craftingMode || TreeInventory.revision().matches(analyzedStock, checkedTools));
    }

    public Analysis latestAnalysis() {
        return requestedBranches == null ? cachedAnalysis : null;
    }

    public boolean advanceAnalysis(long deadline) {
        if (analysisJob == null && analysisCurrent()) return true;
        return advanceAnalysis(deadline, deadline == Long.MAX_VALUE ? Integer.MAX_VALUE : 512,
            TreeInventory.Snapshot::new);
    }

    boolean advanceAnalysis(long deadline, int stepLimit, java.util.function.Supplier<TreeInventory.Snapshot> stockSource) {
        if (analysisJob == null) {
            analysisJob = new AnalysisJob(stockSource);
        }
        if (!analysisJob.advance(deadline, stepLimit)) return false;
        analysisJob = null;
        return true;
    }

    public Analysis analyze() {
        advanceAnalysis(Long.MAX_VALUE);
        return cachedAnalysis;
    }

    /** The part of each entry in {@link Analysis#costs} that only goes into tools which are in stock already. */
    public List<PlannerAmount> toolCosts() {
        if (cachedAnalysis == null) analyze();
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
        if (cachedAnalysis == null) analyze();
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
        if (cachedAnalysis == null) analyze();
        return Optional.of(createCraftStep(node, PlannerAmount.ONE));
    }

    public Opening requestFor(CraftStep target) {
        if (target == null || target.nodePaths().isEmpty()) return null;
        RecipeTreeNode selected = chainNodes.get(target.nodePaths().get(0));
        if (selected == null || selected.recipe == null || !selected.recipe.ref().key().equals(target.recipe().key())) {
            return null;
        }
        return new Opening(new RecipeTree(this, selected));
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
    }

    private void invalidateAnalysis() {
        analysisJob = null;
        requestedBranches = null;
        plan = null;
        cachedAnalysis = null;
        cachedCraftingSteps = null;
    }

    public static long analysisGameTime() {
        var level = net.minecraft.client.Minecraft.getInstance().level;
        return level == null ? Long.MIN_VALUE : System.nanoTime() / 50_000_000L;
    }

    // From here on these tools are counted by their uses, so they must not be handed out as items as well.
    private static void takeTools(RecipeTreeNode node, Map<String, MutableCost> available, List<ItemStack> tools,
                                  java.util.function.Consumer<ItemStack> found) {
        Set<String> keys = new java.util.HashSet<>(node.explicitChoice ? List.of(node.ingredientKey) : node.alternativeKeys());
        keys.add(node.ingredientKey);
        keys.removeIf(key -> !available.containsKey(key));
        if (keys.isEmpty()) return;
        tools.forEach(stack -> {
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

    public boolean limitsChanged() {
        return expansion == null || expansion.maxDepth != Config.TREE_MAX_DEPTH.get()
            || expansion.maxNodes != Config.TREE_MAX_NODES.get();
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

    /** Client-thread construction. No partial nodes are visible to the session or transfers. */
    /** A cold root lookup must also finish before a restore, shortcut or automatic edit can expand. */
    public static final class LookupJob implements FrameQueue.Job<RecipeTree> {
        private final RecipeLookup.Query query;
        private final java.util.function.Function<List<RecipeRef>, Opening> choose;
        private final long generation = CandidateSupply.recipeGeneration();
        private long sliceNanos = 2_000_000L;
        private Opening opening;
        private boolean failed;

        public LookupJob(ItemStack target, java.util.function.Function<List<RecipeRef>, Opening> choose) {
            query = new RecipeLookup.Query(TreeStacks.copyStack(target));
            this.choose = choose;
        }

        public LookupJob foreground() {
            sliceNanos = 7_000_000L;
            return this;
        }

        public boolean obsolete() { return failed || generation != CandidateSupply.recipeGeneration(); }
        public boolean inputsChanged() { return opening.inputsChanged(); }
        public boolean valid() { return opening != null && opening.valid(); }

        public RecipeTree advance() {
            long deadline = System.nanoTime() + sliceNanos;
            if (opening == null) {
                var choices = query.advance(deadline);
                if (choices == null || System.nanoTime() >= deadline) return null;
                opening = choose.apply(choices);
                if (opening == null) {
                    failed = true;
                    return null;
                }
            }
            return opening.advance(deadline);
        }
    }

    public static final class Opening implements FrameQueue.Job<RecipeTree> {
        private final RecipeTree tree;
        private final long recipes = CandidateSupply.recipeGeneration();
        private long sliceNanos = 2_000_000L;
        private RecipeTreeExpander expander;
        private long bookmarks;

        private java.util.function.Predicate<RecipeTree> validate = result -> true;

        private Opening(RecipeTree tree) {
            this.tree = tree;
        }

        public Opening foreground() {
            sliceNanos = 7_000_000L;
            return this;
        }

        public void inheritPinnedInputs(RecipeTree previous) {
            tree.inheritPinnedInputs(previous);
        }

        public boolean valid() {
            return validate.test(tree);
        }

        public boolean obsolete() {
            return recipes != CandidateSupply.recipeGeneration();
        }

        // A request can spend additional frames encoding hints after expansion.
        public boolean inputsChanged() {
            return bookmarks != NativeBookmarks.revision() || expander.stockChanged();
        }

        public RecipeTree advance() {
            return advance(System.nanoTime() + sliceNanos);
        }

        public RecipeTree advance(long deadline) {
            if (expander == null || bookmarks != NativeBookmarks.revision()) {
                bookmarks = NativeBookmarks.revision();
                tree.resetRoot();
                expander = new RecipeTreeExpander(tree.resolutions, tree.inputSelections, tree.manual);
                expander.begin(tree.root);
            }
            var result = expander.advance(deadline);
            if (result == null) return null;
            if (expander.stockChanged()) {
                expander = null;
                return null;
            }
            tree.finishExpansion(result);
            return tree;
        }
    }

    public static Opening manualOpening(RecipeSnapshot data) {
        return new Opening(new RecipeTree(data, data.outputs().get(0), true, false));
    }

    public static Optional<Opening> open(IRecipeLayoutDrawable<?> layout) {
        return open(layout, null, false);
    }

    public static Optional<Opening> open(IRecipeLayoutDrawable<?> layout, ItemStack selected, boolean manual) {
        String id = selected == null || selected.isEmpty() ? null : IngredientKeys.ingredientKey(selected);
        return RecipeLookup.snapshot(layout).flatMap(data -> outputFor(data, id)
            .map(item -> new Opening(new RecipeTree(data, item, manual, false))));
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

    public static Optional<Opening> restore(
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
        var item = outputFor(data, outputKey).orElse(null);
        if (item == null) return Optional.empty();
        var output = TreeStacks.copyStack(item);
        if (outputCount > 0) output.setCount(Math.min(outputCount, output.getMaxStackSize()));

        var tree = new RecipeTree(data, output, manual, false);
        tree.batches = TreeAmounts.order(batches);
        tree.craftingMode = craftingMode;
        if (restoredResolutions != null) tree.resolutions.putAll(restoredResolutions);
        if (restoredInputs != null) tree.inputSelections.putAll(restoredInputs);
        tree.rootOutputExplicit = explicitOutput && data.outputs().size() > 1;
        return Optional.of(new Opening(tree));
    }

}
