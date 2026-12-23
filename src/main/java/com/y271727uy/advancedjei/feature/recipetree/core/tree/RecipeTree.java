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
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeMath;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.Collection;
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
    private PlannerAmount batches = PlannerAmount.ONE;
    private boolean craftingMode;
    private Analysis cachedAnalysis;
    private List<CraftStep> cachedCraftingSteps;
    // Of the calculation in progress.
    private ToolUses toolUses;
    private long cachedAnalysisTick = Long.MIN_VALUE;
    private Object cachedAnalysisMenu;
    private int analysisRevision;
    private RecipeTreeCycleAnalysis.Job cycleJob;
    private List<RecipeTreeCycleAnalysis.Report> cycleReports = List.of();
    private boolean cycleAnalysisPending;
    private long cycleGeneration;
    private RecipeTreeCycleAnalysis cycleGraph;
    private Map<String, Long> cycleStock;
    private int cachedAnalysisRevision = -1;
    private long cachedCraftingStepsTick = Long.MIN_VALUE;
    private int cachedCraftingStepsRevision = -1;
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

    public void refreshCycleAnalysis() {
        if (root == null || DirectoryRecipePlugin.getJeiRuntime() == null) return;
        if (cycleGraph == null) cycleGraph = new RecipeTreeCycleAnalysis(List.copyOf(chainNodes.values()));
        if (cycleGraph.isEmpty()) return;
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

    public void setCraftingMode(boolean craftingMode) {
        if (this.craftingMode != craftingMode) {
            this.craftingMode = craftingMode;
            invalidateAnalysis();
        }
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

    public void selectInput(RecipeTreeNode node, ItemStack selected) {
        if (node == null || node.choiceKey.isEmpty() || selected == null || selected.isEmpty()) {
            return;
        }
        String selectedKey = IngredientKeys.ingredientKey(selected);
        boolean valid = node.alternatives.stream()
            .anyMatch(stack -> IngredientKeys.ingredientKey(stack).equals(selectedKey));
        if (valid) {
            if (ROOT_OUTPUT_CHOICE.equals(node.choiceKey)) {
                rootStack = TreeStacks.copyStack(selected);
                rootOutputExplicit = true;
                rebuild();
                return;
            }
            inputSelections.put(node.choiceKey, selectedKey);
            rebuild();
        }
    }

    public void clearInputSelection(RecipeTreeNode node) {
        if (node != null && !node.choiceKey.isEmpty()) {
            if (ROOT_OUTPUT_CHOICE.equals(node.choiceKey)) {
                rootStack = rootRecipe.outputs().isEmpty()
                    ? ItemStack.EMPTY
                    : TreeStacks.copyStack(rootRecipe.outputs().get(0));
                rootOutputExplicit = false;
                rebuild();
                return;
            }
            inputSelections.remove(node.choiceKey);
            rebuild();
        }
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
        new RecipeTreeExpander(resolutions, inputSelections, manual).expand(root);
        chainNodes.clear();
        indexChainNodes(root);
    }

    public PlannerAmount idealBatch() {
        return TreeAmounts.order(idealBatch(root, PlannerAmount.ONE, PlannerAmount.ONE));
    }

    public Analysis analyze() {
        long gameTime = craftingMode ? analysisGameTime() : 0L;
        Object menu = craftingMode ? TreeInventory.activeMenu() : null;
        if (cachedAnalysis != null
            && cachedAnalysisRevision == analysisRevision
            && (!craftingMode || (cachedAnalysisMenu == menu && cachedAnalysisTick == gameTime))) {
            return cachedAnalysis;
        }
        Map<String, MutableCost> totalCosts = new LinkedHashMap<>();
        Map<String, MutableCost> totalRemainders = new LinkedHashMap<>();
        resetProgress(root);
        resetAmounts(root);
        PlannerAmount rootUnits = batches.multiply(rootStack.getCount());
        toolUses = new ToolUses();
        calculatePlan(root, rootUnits, totalCosts, totalRemainders);

        Map<String, MutableCost> missingCosts = new LinkedHashMap<>();
        Map<String, Long> inventoryAmounts = Map.of();
        if (craftingMode) {
            inventoryAmounts = TreeInventory.inventoryAmounts();
            toolUses = new ToolUses();
            calculateProgress(root, rootUnits, TreeInventory.inventorySnapshot(), missingCosts);
        }

        List<Cost> costs = new ArrayList<>(totalCosts.size());
        for (Map.Entry<String, MutableCost> entry : totalCosts.entrySet()) {
            MutableCost total = entry.getValue();
            MutableCost missingCost = craftingMode ? missingCosts.get(entry.getKey()) : null;
            PlannerAmount missing = craftingMode ? (missingCost == null ? PlannerAmount.ZERO : missingCost.amount) : total.amount;
            long supplied = craftingMode ? TreeInventory.inventoryAmount(total.alternatives, inventoryAmounts) : 0;
            costs.add(new Cost(total.stack, total.alternatives, total.amount, supplied, missing));
        }

        List<Cost> leftovers = new ArrayList<>(totalRemainders.size());
        for (MutableCost cost : totalRemainders.values()) {
            if (cost.amount.signum() > 0) {
                leftovers.add(new Cost(cost.stack, cost.alternatives, cost.amount, 0, PlannerAmount.ZERO));
            }
        }
        cachedAnalysis = new Analysis(List.copyOf(costs), List.copyOf(leftovers));
        cachedAnalysisRevision = analysisRevision;
        cachedAnalysisTick = gameTime;
        cachedAnalysisMenu = menu;
        cachedCraftingSteps = null;
        return cachedAnalysis;
    }

    public List<CraftStep> craftingSteps() {
        analyze();
        if (cachedCraftingSteps != null
            && cachedCraftingStepsRevision == cachedAnalysisRevision
            && cachedCraftingStepsTick == cachedAnalysisTick) {
            return cachedCraftingSteps;
        }
        Map<String, MutableCraftStep> steps = new LinkedHashMap<>();
        collectCraftSteps(root, steps, false);
        cachedCraftingSteps = steps.values().stream()
            .map(MutableCraftStep::freeze)
            .toList();
        cachedCraftingStepsRevision = cachedAnalysisRevision;
        cachedCraftingStepsTick = cachedAnalysisTick;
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
        analysisRevision++;
        cachedAnalysis = null;
        cachedCraftingSteps = null;
        cachedAnalysisTick = Long.MIN_VALUE;
        cachedCraftingStepsTick = Long.MIN_VALUE;
        cachedAnalysisRevision = -1;
        cachedCraftingStepsRevision = -1;
    }

    public static long analysisGameTime() {
        var level = net.minecraft.client.Minecraft.getInstance().level;
        return level == null ? Long.MIN_VALUE : System.nanoTime() / 50_000_000L;
    }

    private PlannerAmount idealBatch(RecipeTreeNode node, PlannerAmount total, PlannerAmount amount) {
        if (node == null || node.recipe == null) {
            return total;
        }
        long divisor = node.duplicatesTemplate() ? 1 : node.recipe.outputAmount(node.ingredientKey);
        if (divisor > 0) {
            PlannerAmount output = PlannerAmount.of(divisor);
            PlannerAmount multiple = output.divide(output.gcd(amount));
            total = total.multiply(multiple.divide(total.gcd(multiple))).min(TreeAmounts.MAX);
        }
        for (RecipeTreeNode child : node.children) {
            // Tools are not used up, so they cannot leave anything over.
            if (ToolUses.wear(node.recipe, child.stack) != null) continue;
            total = idealBatch(child, total, amount.multiply(child.stack.getCount()));
        }
        return total;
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
        CostLedger.add(remainders, node.stack, surplus);
        for (ItemStack output : recipe.outputsFor(node.ingredientKey)) {
            if (!IngredientKeys.ingredientKey(output).equals(node.ingredientKey)) {
                CostLedger.add(remainders, output, crafts.multiply(output.getCount()));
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
        node.remaining = remaining;
        boolean supplied = desired.compareTo(remaining) > 0;
        if (remaining.signum() <= 0) {
            complete(node);
            return;
        }
        node.progress = supplied ? Progress.PARTIAL : Progress.UNSTARTED;
        RecipeSnapshot recipe = node.recipe;
        if (recipe == null || node.children.isEmpty()) {
            CostLedger.addCost(missingCosts, node, remaining);
            return;
        }

        if (node.duplicatesTemplate()) {
            PlannerAmount copies = supplied ? remaining : remaining.subtract(1);
            node.remaining = copies;
            for (RecipeTreeNode child : node.children) {
                PlannerAmount count = child.ingredientKey.equals(node.ingredientKey) ? (supplied ? PlannerAmount.ZERO : PlannerAmount.ONE)
                    : copies.multiply(child.stack.getCount());
                if (count.isZero()) complete(child);
                else calculateProgress(child, count, available, missingCosts);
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
                PlannerAmount tools = toolUses.take(wear, child, crafts, found -> takeTools(child, available, found));
                if (tools.isZero()) complete(child);
                else calculateProgress(child, tools, available, missingCosts);
            }
            childProgress |= child.progress != Progress.UNSTARTED;
        }
        if (node.progress == Progress.UNSTARTED && childProgress) {
            node.progress = Progress.PARTIAL;
        }
        for (ItemStack output : recipe.outputsFor(node.ingredientKey)) {
            PlannerAmount produced = crafts.multiply(output.getCount());
            CostLedger.addSupply(available, output, produced);
        }
        // Consume the requested product once, not once per matching output slot.
        CostLedger.consume(available, node.ingredientKey, TreeStacks.mapAmount(node.stack, remaining));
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

    private void collectCraftSteps(RecipeTreeNode node, Map<String, MutableCraftStep> steps, boolean missingOnly) {
        if (node.recipe != null && node.crafts.signum() > 0 && (!missingOnly || node.remaining.signum() > 0)) {
            PlannerAmount craftBatches = node.remaining.signum() > 0
                ? node.remaining.ceilDiv(PlannerAmount.of(node.duplicatesTemplate() ? 1
                    : Math.max(1, node.recipe.outputAmount(node.ingredientKey))))
                : node.crafts;
            addCraftStep(node, craftBatches, steps);
        }
        for (RecipeTreeNode child : node.children) {
            collectCraftSteps(child, steps, missingOnly);
        }
    }

    private void addCraftStep(RecipeTreeNode node, PlannerAmount craftBatches, Map<String, MutableCraftStep> steps) {
        List<String> selectedInputs = selectedInputsFor(node);
        String signature = node.recipe.ref().key() + "|" + node.ingredientKey + "|"
            + String.join(",", selectedInputs);
        List<ItemStack> alternatives = node.explicitChoice ? List.of(node.stack) : node.alternatives;
        MutableCraftStep step = steps.get(signature);
        if (step == null) {
            steps.put(signature, new MutableCraftStep(node, alternatives, selectedInputs, craftBatches));
        } else {
            step.mergeAlternatives(alternatives);
            step.batches = step.batches.add(craftBatches);
            step.remaining = step.remaining.add(node.remaining);
            step.total = step.total.add(node.amount);
            step.nodePaths.add(node.path);
            if (step.progress != node.progress) {
                step.progress = Progress.PARTIAL;
            }
        }
    }

    private List<String> selectedInputsFor(RecipeTreeNode node) {
        List<String> selectedInputs = new ArrayList<>(java.util.Collections.nCopies(
            node.recipe.inputSlotCount(),
            ""
        ));
        for (RecipeTreeNode child : node.children) {
            if (!child.explicitChoice) {
                continue;
            }
            for (int slotIndex : child.inputSlotIndexes) {
                if (slotIndex >= 0 && slotIndex < selectedInputs.size()) {
                    selectedInputs.set(slotIndex, child.ingredientKey);
                }
            }
        }
        return selectedInputs;
    }

    private CraftStep createCraftStep(RecipeTreeNode node, PlannerAmount craftBatches) {
        return new CraftStep(
            node.recipe.ref(),
            node.stack,
            node.explicitChoice ? List.of(node.stack) : node.alternatives,
            selectedInputsFor(node),
            craftBatches,
            node.remaining,
            node.amount,
            node.progress,
            List.of(node.path)
        );
    }

    public static final int MAX_DEPTH = 12;
    public static final int MAX_NODES = 384;

    private static final class MutableCraftStep {
        private final RecipeRef recipe;
        private final ItemStack stack;
        private final List<ItemStack> alternatives = new ArrayList<>();
        private final Set<String> alternativeKeys = new java.util.HashSet<>();
        private final List<String> selectedInputs;
        private PlannerAmount batches;
        private PlannerAmount remaining;
        private PlannerAmount total;
        private Progress progress;
        private final List<String> nodePaths = new ArrayList<>();

        private MutableCraftStep(
            RecipeTreeNode node,
            List<ItemStack> sourceAlternatives,
            List<String> selectedInputs,
            PlannerAmount craftBatches
        ) {
            this.recipe = node.recipe.ref();
            this.stack = node.stack;
            mergeAlternatives(sourceAlternatives);
            this.selectedInputs = selectedInputs;
            this.batches = craftBatches;
            this.remaining = node.remaining;
            this.total = node.amount;
            this.progress = node.progress;
            this.nodePaths.add(node.path);
        }

        private CraftStep freeze() {
            return new CraftStep(recipe, stack, alternatives, selectedInputs, batches, remaining, total, progress, nodePaths);
        }

        private void mergeAlternatives(Collection<ItemStack> candidates) {
            for (ItemStack candidate : candidates) {
                if (alternativeKeys.add(IngredientKeys.ingredientKey(candidate))) {
                    alternatives.add(candidate);
                }
            }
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

    private static Optional<RecipeTree> build(IRecipeLayoutDrawable<?> rootLayout, ItemStack selectedOutput, boolean manual) {
        Optional<RecipeSnapshot> root = RecipeLookup.snapshot(rootLayout);
        if (root.isEmpty() || root.get().outputs().isEmpty()) {
            return Optional.empty();
        }
        RecipeSnapshot rootSnapshot = root.get();
        ItemStack output = rootSnapshot.outputs().get(0);
        if (selectedOutput != null && !selectedOutput.isEmpty()) {
            String selectedKey = IngredientKeys.ingredientKey(selectedOutput);
            output = rootSnapshot.outputs().stream()
                .filter(candidate -> IngredientKeys.ingredientKey(candidate).equals(selectedKey))
                .findFirst()
                .orElse(null);
            if (output == null) return Optional.empty();
        }

        return Optional.of(new RecipeTree(rootSnapshot, output, manual));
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
        if (rootRef == null) {
            return Optional.empty();
        }
        RecipeSnapshot rootSnapshot = RecipeLookup.snapshot(rootRef);
        if (rootSnapshot == null || rootSnapshot.outputs().isEmpty()) {
            return Optional.empty();
        }
        ItemStack output = rootSnapshot.outputs().stream()
            .filter(candidate -> IngredientKeys.ingredientKey(candidate).equals(outputKey))
            .findFirst()
            .orElse(rootSnapshot.outputs().get(0))
            .copy();
        if (outputCount > 0) {
            output.setCount(Math.min(output.getMaxStackSize(), outputCount));
        }
        RecipeTree restored = new RecipeTree(rootSnapshot, output, manual, false);
        restored.batches = TreeAmounts.order(batches);
        restored.craftingMode = craftingMode;
        if (restoredResolutions != null) {
            restored.resolutions.putAll(restoredResolutions);
        }
        if (restoredInputs != null) {
            restored.inputSelections.putAll(restoredInputs);
        }
        restored.rootOutputExplicit = explicitOutput && rootSnapshot.outputs().size() > 1;
        restored.rebuild();
        return Optional.of(restored);
    }

    private static void resetAmounts(RecipeTreeNode node) {
        node.amount = PlannerAmount.ZERO;
        for (RecipeTreeNode child : node.children) resetAmounts(child);
    }

    private static void resetProgress(RecipeTreeNode node) {
        node.progress = Progress.UNSTARTED;
        node.crafts = PlannerAmount.ZERO;
        node.remaining = PlannerAmount.ZERO;
        for (RecipeTreeNode child : node.children) {
            resetProgress(child);
        }
    }

    private static void complete(RecipeTreeNode node) {
        node.progress = Progress.COMPLETED;
        for (RecipeTreeNode child : node.children) {
            complete(child);
        }
    }
}
