package com.y271727uy.advancedjei.feature.recipetree.core.tree;

import com.y271727uy.advancedjei.feature.recipetree.core.model.Analysis;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Cost;
import com.y271727uy.advancedjei.feature.recipetree.core.model.CraftStep;
import com.y271727uy.advancedjei.feature.recipetree.core.model.CycleMaterial;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Progress;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeInput;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeRef;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.TreeInventory;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.runtime.IJeiRuntime;
import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Differential check comparing incremental {@link RecipeTree#advanceAnalysis} (including 1-step slices,
 * mid-flight invisibility, tools, byproducts, templates, and branch folding) against the original
 * recursive calculatePlan / calculateProgress algorithm.
 */
public final class RecipeTreeAnalysisCheck {
    private static final IRecipeCategory<?> CRAFTING_CATEGORY = (IRecipeCategory<?>) Proxy.newProxyInstance(
        IRecipeCategory.class.getClassLoader(),
        new Class<?>[]{IRecipeCategory.class},
        (proxy, method, args) -> switch (method.getName()) {
            case "getRecipeType" -> RecipeTypes.CRAFTING;
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> "CraftingCategory";
            default -> null;
        }
    );

    private static final class HammerItem extends Item {
        HammerItem() {
            super(new Properties().durability(10));
        }

        @Override
        public boolean hasCraftingRemainingItem(ItemStack stack) {
            return true;
        }

        @Override
        public ItemStack getCraftingRemainingItem(ItemStack stack) {
            ItemStack next = stack.copyWithCount(1);
            int damage = next.getDamageValue() + 1;
            if (damage >= next.getMaxDamage()) return ItemStack.EMPTY;
            next.setDamageValue(damage);
            return next;
        }
    }

    private static final class PressItem extends Item {
        PressItem() {
            super(new Properties().stacksTo(16));
        }

        @Override
        public boolean hasCraftingRemainingItem(ItemStack stack) {
            return true;
        }

        @Override
        public ItemStack getCraftingRemainingItem(ItemStack stack) {
            return stack.copyWithCount(1);
        }
    }

    private static HammerItem hammer;
    private static PressItem press;

    private static void expect(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static ItemStack stack(Item item, int count) {
        return new ItemStack(item, count);
    }

    private static ItemStack damagedHammer(int damage) {
        ItemStack s = new ItemStack(hammer, 1);
        s.setDamageValue(damage);
        return s;
    }

    private static RecipeSnapshot recipe(String id, List<ItemStack> outputs, List<List<ItemStack>> inputs) {
        var ref = new RecipeRef(CRAFTING_CATEGORY, id, "crafting|" + id, "test:" + id);
        var recipeInputs = new ArrayList<RecipeInput>(inputs.size());
        var cycleInputs = new ArrayList<List<CycleMaterial>>(inputs.size());
        for (int i = 0; i < inputs.size(); i++) {
            var alts = inputs.get(i);
            recipeInputs.add(new RecipeInput(alts, List.of(i)));
            var cm = new ArrayList<CycleMaterial>(alts.size());
            for (var alt : alts) cm.add(new CycleMaterial(IngredientKeys.ingredientKey(alt), alt.getCount()));
            cycleInputs.add(cm);
        }
        var outputSlots = new ArrayList<List<ItemStack>>(outputs.size());
        var cycleOutputs = new ArrayList<List<CycleMaterial>>(outputs.size());
        for (var out : outputs) {
            outputSlots.add(List.of(out));
            cycleOutputs.add(List.of(new CycleMaterial(IngredientKeys.ingredientKey(out), out.getCount())));
        }
        return new RecipeSnapshot(ref, recipeInputs, inputs.size(), false, outputs, outputSlots,
            cycleInputs, cycleOutputs, "");
    }

    private static RecipeTreeNode node(ItemStack stack, RecipeSnapshot recipe, List<ItemStack> alts,
                                       String path, int slotIndex, boolean explicit) {
        return new RecipeTreeNode(stack, recipe, alts, path.equals("root") ? "root-output" : path + "/choice",
            path, path.equals("root") ? List.of() : List.of(slotIndex), explicit);
    }

    private static RecipeTreeNode cloneTree(RecipeTreeNode src) {
        var copy = new RecipeTreeNode(src.stack, src.recipe, src.alternatives, src.choiceKey,
            src.path, src.inputSlotIndexes, src.explicitChoice);
        copy.expanded = src.expanded;
        copy.showIdle = src.showIdle;
        for (var child : src.children) copy.children.add(cloneTree(child));
        return copy;
    }

    private static void collectNodes(RecipeTreeNode root, List<RecipeTreeNode> out) {
        out.add(root);
        for (var child : root.children) collectNodes(child, out);
    }

    // Exact legacy recursive reference matching HEAD's RecipeTree.analyze / changeBranches.
    private record ReferenceResult(
        Analysis analysis,
        List<PlannerAmount> toolCosts,
        List<CraftStep> steps,
        List<NodeState> nodes
    ) {}

    private record NodeState(
        String path, PlannerAmount amount, PlannerAmount crafts, PlannerAmount cost,
        PlannerAmount remaining, Progress progress, boolean expanded, boolean showIdle, boolean toolCovered
    ) {}

    private static ReferenceResult runLegacy(RecipeTreeNode templateRoot, PlannerAmount batches,
                                             boolean craftingMode, RecipeTree.BranchAction action,
                                             List<ItemStack> stockStacks) {
        RecipeTreeNode root = cloneTree(templateRoot);
        var tree = new RecipeTree(root.recipe, root);
        tree.setBatches(batches);
        tree.setCraftingMode(craftingMode);

        var allNodes = new ArrayList<RecipeTreeNode>();
        collectNodes(root, allNodes);
        var pass = new RecipeTreeNode.ProgressPass();
        for (var n : allNodes) n.pass = pass;

        if (action == RecipeTree.BranchAction.FOLD_COMPLETE) {
            for (var n : allNodes) n.showIdle = false;
        }

        PlannerAmount rootUnits = batches.multiply(root.stack.getCount());
        for (var n : allNodes) {
            n.amount = PlannerAmount.ZERO;
            n.crafts = PlannerAmount.ZERO;
            n.cost = PlannerAmount.ZERO;
        }
        Map<String, MutableCost> totals = new LinkedHashMap<>();
        Map<String, MutableCost> remainders = new LinkedHashMap<>();
        legacyCalculatePlan(root, rootUnits, totals, remainders, new ToolUses());
        List<Cost> leftovers = new ArrayList<>();
        for (MutableCost c : remainders.values()) {
            if (c.amount.signum() > 0) leftovers.add(new Cost(c.stack, c.alternatives, c.amount, 0, PlannerAmount.ZERO));
        }

        boolean runInventory = craftingMode || action != null;
        pass.begin(runInventory);
        Map<String, MutableCost> missingCosts = new LinkedHashMap<>();
        TreeInventory.Snapshot snap = TreeInventory.Snapshot.of(stockStacks);
        while (snap.copyNext()) {}
        if (runInventory) {
            legacyCalculateProgress(root, rootUnits, snap.available(), missingCosts, new ToolUses(), stockStacks);
        }
        if (action != null) {
            legacyChangeBranches(root, action);
            if (!craftingMode) pass.begin(false);
        }

        List<Cost> costs = new ArrayList<>(totals.size());
        for (var entry : totals.entrySet()) {
            MutableCost total = entry.getValue();
            MutableCost missingCost = craftingMode ? missingCosts.get(entry.getKey()) : null;
            PlannerAmount missing = craftingMode ? (missingCost == null ? PlannerAmount.ZERO : missingCost.amount) : total.amount;
            long supplied = !craftingMode ? 0L : TreeInventory.inventoryAmount(total.alternatives, snap.totals());
            costs.add(new Cost(total.stack, total.alternatives, total.amount, supplied, missing));
        }

        Analysis analysis = new Analysis(List.copyOf(costs), List.copyOf(leftovers));
        Map<String, MutableCost> covered = new LinkedHashMap<>();
        legacyCollectToolCosts(root, false, covered);
        List<PlannerAmount> toolCosts = new ArrayList<>(totals.size());
        for (String key : totals.keySet()) {
            var c = covered.get(key);
            toolCosts.add(c == null ? PlannerAmount.ZERO : c.amount);
        }

        List<NodeState> states = new ArrayList<>(allNodes.size());
        for (var n : allNodes) {
            states.add(new NodeState(n.path, n.amount, n.crafts, n.cost, n.remaining(), n.progress(),
                n.expanded, n.showIdle, n.toolCovered()));
        }

        // Reuse RecipeTree's grouping logic on a freshly analyzed sync tree? Instead compute steps from legacy nodes.
        return new ReferenceResult(analysis, toolCosts, List.of(), states);
    }

    private static void legacyCalculatePlan(RecipeTreeNode node, PlannerAmount desired,
                                            Map<String, MutableCost> costs, Map<String, MutableCost> remainders,
                                            ToolUses toolUses) {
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
                if (count.signum() > 0) legacyCalculatePlan(child, count, costs, remainders, toolUses);
            }
            return;
        }
        long outputAmount = recipe.outputAmount(node.ingredientKey);
        PlannerAmount crafts = remaining.ceilDiv(PlannerAmount.of(Math.max(1, outputAmount)));
        node.crafts = crafts;
        for (RecipeTreeNode child : node.children) {
            var wear = ToolUses.wear(recipe, child.stack);
            if (wear == null) {
                legacyCalculatePlan(child, crafts.multiply(child.stack.getCount()), costs, remainders, toolUses);
                continue;
            }
            legacyCalculatePlan(child, toolUses.take(wear, child, crafts, stock -> {}), costs, remainders, toolUses);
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

    private static void legacyCalculateProgress(RecipeTreeNode node, PlannerAmount desired,
                                                Map<String, MutableCost> available, Map<String, MutableCost> missingCosts,
                                                ToolUses toolUses, List<ItemStack> stockStacks) {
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
                PlannerAmount count = child.ingredientKey.equals(node.ingredientKey)
                    ? (supplied ? PlannerAmount.ZERO : PlannerAmount.ONE)
                    : copies.multiply(child.stack.getCount());
                if (!count.isZero()) legacyCalculateProgress(child, count, available, missingCosts, toolUses, stockStacks);
            }
            return;
        }
        PlannerAmount crafts = remaining.ceilDiv(PlannerAmount.of(Math.max(1, recipe.outputAmount(node.ingredientKey))));
        boolean childProgress = false;
        for (RecipeTreeNode child : node.children) {
            var wear = ToolUses.wear(recipe, child.stack);
            if (wear == null) {
                legacyCalculateProgress(child, crafts.multiply(child.stack.getCount()), available, missingCosts, toolUses, stockStacks);
            } else {
                PlannerAmount tools = toolUses.take(wear, child, crafts, found -> {
                    Set<String> keys = new HashSet<>(child.explicitChoice ? List.of(child.ingredientKey) : child.alternativeKeys());
                    keys.add(child.ingredientKey);
                    keys.removeIf(key -> !available.containsKey(key));
                    if (keys.isEmpty()) return;
                    for (var s : stockStacks) {
                        if (s != null && !s.isEmpty() && keys.contains(IngredientKeys.ingredientKey(s))) found.accept(s);
                    }
                    keys.forEach(available::remove);
                });
                if (!tools.isZero()) legacyCalculateProgress(child, tools, available, missingCosts, toolUses, stockStacks);
            }
            childProgress |= child.progress() != Progress.UNSTARTED;
        }
        if (node.progress() == Progress.UNSTARTED && childProgress) {
            node.recordProgress(remaining, Progress.PARTIAL);
        }
        for (ItemStack output : recipe.outputsFor(node.ingredientKey)) {
            CostLedger.addSupply(available, output, crafts.multiply(output.getCount()));
        }
        CostLedger.consumeItem(available, node.ingredientKey, remaining);
    }

    private static boolean legacyChangeBranches(RecipeTreeNode node, RecipeTree.BranchAction action) {
        if (action == RecipeTree.BranchAction.SHOW_MISSING && node.progress() == Progress.COMPLETED) return false;
        if (node.children.isEmpty()) return node.remaining().signum() > 0;
        boolean missing = false;
        for (var child : node.children) missing |= legacyChangeBranches(child, action);
        if (action == RecipeTree.BranchAction.FOLD_COMPLETE && node.progress() == Progress.COMPLETED) node.setExpanded(false);
        if (action == RecipeTree.BranchAction.SHOW_MISSING && missing) node.setExpanded(true);
        return missing;
    }

    private static void legacyCollectToolCosts(RecipeTreeNode node, boolean covered, Map<String, MutableCost> costs) {
        covered |= node.toolCovered();
        if (covered) CostLedger.addCost(costs, node, node.cost);
        for (var child : node.children) legacyCollectToolCosts(child, covered, costs);
    }

    private static void assertEqualCosts(String label, List<Cost> expected, List<Cost> actual) {
        expect(expected.size() == actual.size(), label + " size mismatch: " + expected.size() + " vs " + actual.size());
        for (int i = 0; i < expected.size(); i++) {
            Cost e = expected.get(i);
            Cost a = actual.get(i);
            expect(IngredientKeys.ingredientKey(e.stack()).equals(IngredientKeys.ingredientKey(a.stack())),
                label + "[" + i + "] key mismatch");
            expect(e.required().equals(a.required()), label + "[" + i + "] required mismatch: " + e.required() + " vs " + a.required());
            expect(e.supplied() == a.supplied(), label + "[" + i + "] supplied mismatch: " + e.supplied() + " vs " + a.supplied());
            expect(e.missing().equals(a.missing()), label + "[" + i + "] missing mismatch: " + e.missing() + " vs " + a.missing());
        }
    }

    private static void verify(String name, RecipeTreeNode templateRoot, PlannerAmount batches,
                               boolean craftingMode, RecipeTree.BranchAction action, List<ItemStack> stockStacks) {
        ReferenceResult ref = runLegacy(templateRoot, batches, craftingMode, action, stockStacks);

        // Compare sync (Integer.MAX_VALUE) and incremental (stepLimit = 1, 3, 7) against legacy reference.
        List<CraftStep> syncSteps = null;
        for (int stepLimit : new int[]{Integer.MAX_VALUE, 1, 3, 7}) {
            RecipeTreeNode root = cloneTree(templateRoot);
            RecipeTree tree = new RecipeTree(root.recipe, root);
            tree.setBatches(batches);
            tree.setCraftingMode(craftingMode);
            if (action != null) tree.changeBranches(action);

            // Expired deadline must not finish or leak partial analysis.
            if (stepLimit == 1) {
                expect(!tree.advanceAnalysis(Long.MIN_VALUE, 1, () -> TreeInventory.Snapshot.of(stockStacks)),
                    name + " expired deadline completed");
                expect(tree.latestAnalysis() == null, name + " leaked partial analysis");
            }

            int frames = 1;
            while (!tree.advanceAnalysis(Long.MAX_VALUE, stepLimit, () -> TreeInventory.Snapshot.of(stockStacks))) {
                expect(tree.latestAnalysis() == null, name + " leaked analysis at frame " + frames);
                expect(++frames <= 50000, name + " did not terminate");
            }
            if (stepLimit == 1) expect(frames > 1, name + " should span multiple slices");

            Analysis actual = tree.latestAnalysis();
            expect(actual != null, name + " missing final analysis");
            assertEqualCosts(name + "(step=" + stepLimit + ").costs", ref.analysis.costs(), actual.costs());
            assertEqualCosts(name + "(step=" + stepLimit + ").leftovers", ref.analysis.leftovers(), actual.leftovers());
            expect(ref.toolCosts.equals(tree.toolCosts()), name + "(step=" + stepLimit + ").toolCosts mismatch");

            var actualNodes = new ArrayList<RecipeTreeNode>();
            collectNodes(tree.root(), actualNodes);
            expect(actualNodes.size() == ref.nodes.size(), name + " node count mismatch");
            for (int i = 0; i < actualNodes.size(); i++) {
                var a = actualNodes.get(i);
                var e = ref.nodes.get(i);
                expect(a.path.equals(e.path), name + " path mismatch");
                expect(a.amount.equals(e.amount), name + " amount mismatch at " + a.path + ": " + e.amount + " vs " + a.amount);
                expect(a.crafts.equals(e.crafts), name + " crafts mismatch at " + a.path + ": " + e.crafts + " vs " + a.crafts);
                expect(a.cost.equals(e.cost), name + " cost mismatch at " + a.path + ": " + e.cost + " vs " + a.cost);
                expect(a.remaining().equals(e.remaining), name + " remaining mismatch at " + a.path + ": " + e.remaining + " vs " + a.remaining());
                expect(a.progress() == e.progress, name + " progress mismatch at " + a.path + ": " + e.progress + " vs " + a.progress());
                expect(a.expanded == e.expanded, name + " expanded mismatch at " + a.path);
                expect(a.showIdle == e.showIdle, name + " showIdle mismatch at " + a.path);
                expect(a.toolCovered() == e.toolCovered, name + " toolCovered mismatch at " + a.path);
            }

            List<CraftStep> steps = tree.craftingSteps();
            if (syncSteps == null) syncSteps = steps;
            else {
                expect(syncSteps.size() == steps.size(), name + " steps size mismatch");
                for (int i = 0; i < steps.size(); i++) {
                    var s0 = syncSteps.get(i);
                    var s1 = steps.get(i);
                    expect(s0.recipe().key().equals(s1.recipe().key())
                        && s0.batches().equals(s1.batches())
                        && s0.total().equals(s1.total())
                        && s0.remaining().equals(s1.remaining())
                        && s0.progress() == s1.progress()
                        && s0.nodePaths().equals(s1.nodePaths()), name + " step mismatch at " + i);
                }
            }
        }
    }

    /** Verifies a stock-only refresh keeps the previous analysis and node progress untouched until completion. */
    private static void verifyStockRefreshIsolation(RecipeTreeNode templateRoot, List<ItemStack> stock1, List<ItemStack> stock2) {
        RecipeTreeNode root = cloneTree(templateRoot);
        RecipeTree tree = new RecipeTree(root.recipe, root);
        tree.setBatches(PlannerAmount.of(4));
        tree.setCraftingMode(true);
        while (!tree.advanceAnalysis(Long.MAX_VALUE, Integer.MAX_VALUE, () -> TreeInventory.Snapshot.of(stock1))) {}

        Analysis first = tree.latestAnalysis();
        var nodes = new ArrayList<RecipeTreeNode>();
        collectNodes(tree.root(), nodes);
        var firstRemaining = nodes.stream().map(RecipeTreeNode::remaining).toList();
        var firstProgress = nodes.stream().map(RecipeTreeNode::progress).toList();

        int frames = 0;
        while (!tree.advanceAnalysis(Long.MAX_VALUE, 1, () -> TreeInventory.Snapshot.of(stock2))) {
            frames++;
            expect(tree.latestAnalysis() == first, "stock refresh replaced cached analysis before finish");
            for (int i = 0; i < nodes.size(); i++) {
                expect(nodes.get(i).remaining().equals(firstRemaining.get(i)), "stock refresh mutated remaining mid-flight");
                expect(nodes.get(i).progress() == firstProgress.get(i), "stock refresh mutated progress mid-flight");
            }
        }
        expect(frames > 1, "stock refresh should span multiple frames");

        ReferenceResult expected = runLegacy(templateRoot, PlannerAmount.of(4), true, null, stock2);
        assertEqualCosts("stockRefresh.costs", expected.analysis.costs(), tree.latestAnalysis().costs());
        for (int i = 0; i < nodes.size(); i++) {
            expect(nodes.get(i).remaining().equals(expected.nodes.get(i).remaining), "stock refresh final remaining mismatch");
            expect(nodes.get(i).progress() == expected.nodes.get(i).progress, "stock refresh final progress mismatch");
        }
    }

    private static RecipeTreeNode buildByproductAndToolTree() {
        // Root: 1 diamond_block -> 2 gold_ingot + 1 iron_ingot + 1 redstone + 1 hammer + 1 press
        // gold_ingot (yields 2 gold_ingot + 1 iron_ingot byproduct) from 3 coal + 1 hammer
        // iron_ingot (yields 1 iron_ingot) from 2 copper_ingot + 1 press
        // redstone (yields 2 redstone) from 1 oak_planks (alternatives: oak_planks / spruce_planks)
        // hammer (yields 1 hammer) from 2 iron_ingot + 1 stick
        RecipeSnapshot rHammer = recipe("hammer", List.of(stack(hammer, 1)),
            List.of(List.of(stack(Items.IRON_INGOT, 2)), List.of(stack(Items.STICK, 1))));
        RecipeSnapshot rGold = recipe("gold", List.of(stack(Items.GOLD_INGOT, 2), stack(Items.IRON_INGOT, 1)),
            List.of(List.of(stack(Items.COAL, 3)), List.of(stack(hammer, 1))));
        RecipeSnapshot rIron = recipe("iron", List.of(stack(Items.IRON_INGOT, 1)),
            List.of(List.of(stack(Items.COPPER_INGOT, 2)), List.of(stack(press, 1))));
        RecipeSnapshot rRedstone = recipe("redstone", List.of(stack(Items.REDSTONE, 2)),
            List.of(List.of(stack(Items.OAK_PLANKS, 1), stack(Items.SPRUCE_PLANKS, 1))));
        RecipeSnapshot rRoot = recipe("root", List.of(stack(Items.DIAMOND_BLOCK, 1)),
            List.of(List.of(stack(Items.GOLD_INGOT, 2)), List.of(stack(Items.IRON_INGOT, 1)),
                List.of(stack(Items.REDSTONE, 1)), List.of(stack(hammer, 1)), List.of(stack(press, 1))));

        var root = node(stack(Items.DIAMOND_BLOCK, 1), rRoot, List.of(stack(Items.DIAMOND_BLOCK, 1)), "root", 0, false);

        var nGold = node(stack(Items.GOLD_INGOT, 2), rGold, List.of(stack(Items.GOLD_INGOT, 2)), "root/gold", 0, false);
        nGold.children.add(node(stack(Items.COAL, 3), null, List.of(stack(Items.COAL, 3)), "root/gold/coal", 0, false));
        var nGoldHammer = node(stack(hammer, 1), rHammer, List.of(stack(hammer, 1)), "root/gold/hammer", 1, false);
        nGoldHammer.children.add(node(stack(Items.IRON_INGOT, 2), null, List.of(stack(Items.IRON_INGOT, 2)), "root/gold/hammer/iron", 0, false));
        nGoldHammer.children.add(node(stack(Items.STICK, 1), null, List.of(stack(Items.STICK, 1)), "root/gold/hammer/stick", 1, false));
        nGold.children.add(nGoldHammer);

        var nIron = node(stack(Items.IRON_INGOT, 1), rIron, List.of(stack(Items.IRON_INGOT, 1)), "root/iron", 1, false);
        nIron.children.add(node(stack(Items.COPPER_INGOT, 2), null, List.of(stack(Items.COPPER_INGOT, 2)), "root/iron/copper", 0, false));
        nIron.children.add(node(stack(press, 1), null, List.of(stack(press, 1)), "root/iron/press", 1, false));

        var nRedstone = node(stack(Items.REDSTONE, 1), rRedstone, List.of(stack(Items.REDSTONE, 1)), "root/redstone", 2, false);
        nRedstone.children.add(node(stack(Items.OAK_PLANKS, 1), null,
            List.of(stack(Items.OAK_PLANKS, 1), stack(Items.SPRUCE_PLANKS, 1)), "root/redstone/planks", 0, false));

        var nRootHammer = node(stack(hammer, 1), rHammer, List.of(stack(hammer, 1)), "root/hammer", 3, false);
        nRootHammer.children.add(node(stack(Items.IRON_INGOT, 2), null, List.of(stack(Items.IRON_INGOT, 2)), "root/hammer/iron", 0, false));
        nRootHammer.children.add(node(stack(Items.STICK, 1), null, List.of(stack(Items.STICK, 1)), "root/hammer/stick", 1, false));

        var nRootPress = node(stack(press, 1), null, List.of(stack(press, 1)), "root/press", 4, false);

        root.children.add(nGold);
        root.children.add(nIron);
        root.children.add(nRedstone);
        root.children.add(nRootHammer);
        root.children.add(nRootPress);
        return root;
    }

    private static RecipeTreeNode buildTemplateTree() {
        Item tmpl = Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE;
        RecipeSnapshot rDup = recipe("dup_template", List.of(stack(tmpl, 2)),
            List.of(List.of(stack(tmpl, 1)), List.of(stack(Items.DIAMOND, 7)), List.of(stack(Items.NETHERRACK, 1))));
        RecipeSnapshot rRoot = recipe("use_template", List.of(stack(Items.NETHERITE_INGOT, 1)),
            List.of(List.of(stack(tmpl, 3)), List.of(stack(Items.GOLD_INGOT, 4))));

        var root = node(stack(Items.NETHERITE_INGOT, 1), rRoot, List.of(stack(Items.NETHERITE_INGOT, 1)), "root", 0, false);
        var nTmpl = node(stack(tmpl, 3), rDup, List.of(stack(tmpl, 3)), "root/tmpl", 0, false);
        nTmpl.children.add(node(stack(tmpl, 1), null, List.of(stack(tmpl, 1)), "root/tmpl/seed", 0, false));
        nTmpl.children.add(node(stack(Items.DIAMOND, 7), null, List.of(stack(Items.DIAMOND, 7)), "root/tmpl/diamond", 1, false));
        nTmpl.children.add(node(stack(Items.NETHERRACK, 1), null, List.of(stack(Items.NETHERRACK, 1)), "root/tmpl/netherrack", 2, false));
        root.children.add(nTmpl);
        root.children.add(node(stack(Items.GOLD_INGOT, 4), null, List.of(stack(Items.GOLD_INGOT, 4)), "root/gold", 1, false));
        return root;
    }

    private static RecipeTreeNode buildRandomTree(Random rng, Item[] pool) {
        return buildRandomNode(rng, pool, "root", 0, 0, new int[]{0});
    }

    private static RecipeTreeNode buildRandomNode(Random rng, Item[] pool, String path, int depth, int slot, int[] idSeq) {
        Item outItem = pool[rng.nextInt(pool.length)];
        int reqCount = 1 + rng.nextInt(3);
        boolean leaf = depth >= 3 || (depth > 0 && rng.nextInt(10) < 4);
        if (leaf) {
            List<ItemStack> alts = new ArrayList<>();
            alts.add(stack(outItem, reqCount));
            if (rng.nextInt(4) == 0) {
                Item alt = pool[rng.nextInt(pool.length)];
                if (alt != outItem) alts.add(stack(alt, reqCount));
            }
            return node(stack(outItem, reqCount), null, alts, path, slot, rng.nextBoolean());
        }

        int childCount = 1 + rng.nextInt(3);
        int yield = 1 + rng.nextInt(4);
        List<ItemStack> outputs = new ArrayList<>();
        outputs.add(stack(outItem, yield));
        if (rng.nextInt(3) == 0) {
            Item by = pool[rng.nextInt(pool.length)];
            if (by != outItem) outputs.add(stack(by, 1 + rng.nextInt(2)));
        }

        List<List<ItemStack>> inputs = new ArrayList<>();
        List<RecipeTreeNode> children = new ArrayList<>();
        for (int i = 0; i < childCount; i++) {
            RecipeTreeNode child;
            if (i == childCount - 1 && rng.nextInt(4) == 0) {
                Item tool = rng.nextBoolean() ? hammer : press;
                if (tool == hammer && rng.nextBoolean()) {
                    RecipeSnapshot rTool = recipe("r" + (++idSeq[0]), List.of(stack(hammer, 1)),
                        List.of(List.of(stack(Items.IRON_INGOT, 1)), List.of(stack(Items.STICK, 1))));
                    child = node(stack(hammer, 1), rTool, List.of(stack(hammer, 1)), path + "/c" + i, i, false);
                    child.children.add(node(stack(Items.IRON_INGOT, 1), null, List.of(stack(Items.IRON_INGOT, 1)),
                        path + "/c" + i + "/i0", 0, false));
                    child.children.add(node(stack(Items.STICK, 1), null, List.of(stack(Items.STICK, 1)),
                        path + "/c" + i + "/i1", 1, false));
                } else {
                    child = node(stack(tool, 1), null, List.of(stack(tool, 1)), path + "/c" + i, i, false);
                }
            } else {
                child = buildRandomNode(rng, pool, path + "/c" + i, depth + 1, i, idSeq);
            }
            children.add(child);
            inputs.add(child.alternatives);
        }
        RecipeSnapshot snap = recipe("r" + (++idSeq[0]), outputs, inputs);
        RecipeTreeNode n = node(stack(outItem, reqCount), snap, List.of(stack(outItem, reqCount)), path, slot, false);
        n.children.addAll(children);
        return n;
    }

    private static RecipeTreeNode buildLargeTree(Item[] pool, int targetNodes) {
        Random rng = new Random(99887766L);
        var queue = new java.util.ArrayDeque<RecipeTreeNode>();
        int[] idSeq = {0};
        int[] count = {1};
        Item rootItem = pool[0];
        var rootInputs = new ArrayList<List<ItemStack>>();
        var rootChildren = new ArrayList<RecipeTreeNode>();
        for (int i = 0; i < 4; i++) {
            Item childItem = pool[1 + i];
            var child = node(stack(childItem, 2), null, List.of(stack(childItem, 2)), "root/c" + i, i, false);
            rootChildren.add(child);
            rootInputs.add(child.alternatives);
        }
        RecipeSnapshot rootSnap = recipe("big_0", List.of(stack(rootItem, 1)), rootInputs);
        RecipeTreeNode root = node(stack(rootItem, 1), rootSnap, List.of(stack(rootItem, 1)), "root", 0, false);
        root.children.addAll(rootChildren);
        count[0] += rootChildren.size();
        for (int i = 0; i < root.children.size(); i++) {
            queue.add(root.children.get(i));
        }

        // Expand breadth-first until targetNodes reached.
        Map<RecipeTreeNode, RecipeTreeNode> parentOf = new java.util.IdentityHashMap<>();
        Map<RecipeTreeNode, Integer> indexOf = new java.util.IdentityHashMap<>();
        for (int i = 0; i < root.children.size(); i++) {
            parentOf.put(root.children.get(i), root);
            indexOf.put(root.children.get(i), i);
        }
        while (!queue.isEmpty() && count[0] < targetNodes) {
            var cur = queue.remove();
            int branch = Math.min(3, targetNodes - count[0]);
            if (branch <= 0) break;
            List<List<ItemStack>> ins = new ArrayList<>();
            List<RecipeTreeNode> kids = new ArrayList<>();
            for (int i = 0; i < branch; i++) {
                Item item = (i == branch - 1 && rng.nextInt(8) == 0)
                    ? (rng.nextBoolean() ? hammer : press)
                    : pool[rng.nextInt(pool.length)];
                int qty = (item == hammer || item == press) ? 1 : 1 + rng.nextInt(3);
                var k = node(stack(item, qty), null, List.of(stack(item, qty)), cur.path + "/c" + i, i, false);
                kids.add(k);
                ins.add(k.alternatives);
            }
            List<ItemStack> outs = new ArrayList<>();
            outs.add(stack(cur.stack.getItem(), 1 + rng.nextInt(2)));
            if (rng.nextInt(4) == 0) {
                Item by = pool[rng.nextInt(pool.length)];
                if (by != cur.stack.getItem()) outs.add(stack(by, 1));
            }
            RecipeSnapshot snap = recipe("big_" + (++idSeq[0]), outs, ins);
            RecipeTreeNode replaced = node(cur.stack, snap, cur.alternatives, cur.path,
                cur.inputSlotIndexes.isEmpty() ? 0 : cur.inputSlotIndexes.get(0), cur.explicitChoice);
            replaced.children.addAll(kids);
            RecipeTreeNode parent = parentOf.get(cur);
            int idx = indexOf.get(cur);
            parent.children.set(idx, replaced);
            count[0] += kids.size();
            for (int i = 0; i < kids.size(); i++) {
                if (kids.get(i).stack.getItem() != hammer && kids.get(i).stack.getItem() != press) {
                    parentOf.put(kids.get(i), replaced);
                    indexOf.put(kids.get(i), i);
                    queue.add(kids.get(i));
                }
            }
        }
        return root;
    }

    private static void runAnalysisBenchmark(Item[] pool) {
        RecipeTreeNode bigTemplate = buildLargeTree(pool, 1500);
        var allNodes = new ArrayList<RecipeTreeNode>();
        collectNodes(bigTemplate, allNodes);

        // Simulate a large storage network with 5000 distinct stack entries (different NBT tags).
        List<ItemStack> hugeStock = new ArrayList<>(5000);
        for (int i = 0; i < 4990; i++) {
            ItemStack s = stack(pool[i % pool.length], 16 + (i % 64));
            s.getOrCreateTag().putInt("net_id", i);
            hugeStock.add(s);
        }
        for (Item item : pool) hugeStock.add(stack(item, 12));
        hugeStock.add(damagedHammer(3));
        hugeStock.add(stack(press, 1));

        // Pre-build one Snapshot stock (simulating TreeInventory.current() cached for the tick).
        java.util.function.Supplier<TreeInventory.Snapshot> stockSource = () -> TreeInventory.Snapshot.of(hugeStock);

        // Warmup
        for (int w = 0; w < 3; w++) {
            var root = cloneTree(bigTemplate);
            var tree = new RecipeTree(root.recipe, root);
            tree.setBatches(PlannerAmount.of(10));
            tree.setCraftingMode(true);
            tree.advanceAnalysis(Long.MAX_VALUE, Integer.MAX_VALUE, stockSource);
        }

        // Measure synchronous (legacy blocking in 1 frame)
        int runs = 5;
        long syncMaxNanos = 0, syncTotalNanos = 0;
        for (int r = 0; r < runs; r++) {
            var root = cloneTree(bigTemplate);
            var tree = new RecipeTree(root.recipe, root);
            tree.setBatches(PlannerAmount.of(10));
            tree.setCraftingMode(true);
            long t0 = System.nanoTime();
            tree.advanceAnalysis(Long.MAX_VALUE, Integer.MAX_VALUE, stockSource);
            long dt = System.nanoTime() - t0;
            syncTotalNanos += dt;
            if (dt > syncMaxNanos) syncMaxNanos = dt;
        }

        // Measure incremental (2ms soft budget per frame, 512 step quota)
        long incMaxSliceNanos = 0, incTotalNanos = 0;
        int incFrames = 0;
        for (int r = 0; r < runs; r++) {
            var root = cloneTree(bigTemplate);
            var tree = new RecipeTree(root.recipe, root);
            tree.setBatches(PlannerAmount.of(10));
            tree.setCraftingMode(true);
            int frames = 0;
            while (true) {
                long t0 = System.nanoTime();
                boolean done = tree.advanceAnalysis(t0 + 2_000_000L, 512, stockSource);
                long dt = System.nanoTime() - t0;
                incTotalNanos += dt;
                if (dt > incMaxSliceNanos) incMaxSliceNanos = dt;
                frames++;
                if (done) break;
            }
            incFrames = frames;
        }

        System.out.printf("Analysis benchmark (%d nodes x %d stock entries, avg over %d runs):%n",
            allNodes.size(), hugeStock.size(), runs);
        System.out.printf("  Sync blocking  : avg=%6.2f ms, max single-frame=%6.2f ms (1 frame)%n",
            (syncTotalNanos / (double) runs) / 1_000_000.0, syncMaxNanos / 1_000_000.0);
        System.out.printf("  Incremental 2ms: avg=%6.2f ms, max single-frame=%6.2f ms (%d frames)%n",
            (incTotalNanos / (double) runs) / 1_000_000.0, incMaxSliceNanos / 1_000_000.0, incFrames);
    }

    private static void installTestJeiRuntime() throws Exception {
        IIngredientHelper<ItemStack> itemHelper = (IIngredientHelper<ItemStack>) Proxy.newProxyInstance(
            IIngredientHelper.class.getClassLoader(),
            new Class<?>[]{IIngredientHelper.class},
            (proxy, method, args) -> {
                if ("getUniqueId".equals(method.getName())) {
                    ItemStack s = (ItemStack) args[0];
                    if (s.getItem() == hammer) return "test:hammer";
                    if (s.getItem() == press) return "test:press";
                    String base = BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
                    if (s.hasTag() && s.getTag().contains("net_id")) {
                        return base + "#" + s.getTag().getInt("net_id");
                    }
                    return base;
                }
                return null;
            }
        );
        IIngredientManager manager = (IIngredientManager) Proxy.newProxyInstance(
            IIngredientManager.class.getClassLoader(),
            new Class<?>[]{IIngredientManager.class},
            (proxy, method, args) -> "getIngredientHelper".equals(method.getName()) ? itemHelper : null
        );
        IJeiRuntime runtime = (IJeiRuntime) Proxy.newProxyInstance(
            IJeiRuntime.class.getClassLoader(),
            new Class<?>[]{IJeiRuntime.class},
            (proxy, method, args) -> "getIngredientManager".equals(method.getName()) ? manager : null
        );
        var field = DirectoryRecipePlugin.class.getDeclaredField("active");
        field.setAccessible(true);
        field.set(null, runtime);
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        try {
            Bootstrap.bootStrap();
        } catch (Throwable ignored) {
            // Forge's NetworkHooks.init() fails outside ModLauncher, after BuiltInRegistries are bootstrapped.
        }
        if (net.minecraftforge.registries.ForgeRegistries.ITEMS instanceof net.minecraftforge.registries.ForgeRegistry<Item> reg) {
            reg.unfreeze();
        }
        for (Class<?> c = BuiltInRegistries.ITEM.getClass(); c != null; c = c.getSuperclass()) {
            try {
                var m = c.getDeclaredMethod("unfreeze");
                m.setAccessible(true);
                m.invoke(BuiltInRegistries.ITEM);
                break;
            } catch (NoSuchMethodException ignored) {}
        }
        hammer = new HammerItem();
        press = new PressItem();
        net.minecraftforge.registries.ForgeRegistries.ITEMS.register(
            net.minecraft.resources.ResourceLocation.tryParse("test:hammer"), hammer);
        net.minecraftforge.registries.ForgeRegistries.ITEMS.register(
            net.minecraft.resources.ResourceLocation.tryParse("test:press"), press);
        installTestJeiRuntime();

        RecipeTreeNode mainTree = buildByproductAndToolTree();
        List<ItemStack> emptyStock = List.of();
        List<ItemStack> partialStock = List.of(
            stack(Items.GOLD_INGOT, 1),
            stack(Items.COAL, 5),
            stack(Items.COPPER_INGOT, 3),
            stack(Items.SPRUCE_PLANKS, 2),
            damagedHammer(7), // 3 uses left
            stack(press, 1)
        );
        List<ItemStack> richStock = List.of(
            stack(Items.GOLD_INGOT, 10),
            stack(Items.IRON_INGOT, 10),
            stack(Items.REDSTONE, 10),
            damagedHammer(2), // 8 uses left
            damagedHammer(5), // 5 uses left
            stack(press, 2)
        );

        verify("main-empty-craft", mainTree, PlannerAmount.of(1), true, null, emptyStock);
        verify("main-partial-craft-1", mainTree, PlannerAmount.of(1), true, null, partialStock);
        verify("main-partial-craft-6", mainTree, PlannerAmount.of(6), true, null, partialStock);
        verify("main-rich-craft-3", mainTree, PlannerAmount.of(3), true, null, richStock);
        verify("main-preview", mainTree, PlannerAmount.of(4), false, null, partialStock);
        verify("main-fold-craft", mainTree, PlannerAmount.of(3), true, RecipeTree.BranchAction.FOLD_COMPLETE, richStock);
        verify("main-fold-preview", mainTree, PlannerAmount.of(3), false, RecipeTree.BranchAction.FOLD_COMPLETE, richStock);
        verify("main-missing-preview", mainTree, PlannerAmount.of(5), false, RecipeTree.BranchAction.SHOW_MISSING, partialStock);
        verify("main-missing-craft", mainTree, PlannerAmount.of(5), true, RecipeTree.BranchAction.SHOW_MISSING, partialStock);

        RecipeTreeNode tmplTree = buildTemplateTree();
        verify("tmpl-empty", tmplTree, PlannerAmount.of(1), true, null, List.of());
        verify("tmpl-seed", tmplTree, PlannerAmount.of(1), true, null, List.of(
            stack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 1), stack(Items.DIAMOND, 10)));
        verify("tmpl-partial", tmplTree, PlannerAmount.of(2), true, null, List.of(
            stack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 2), stack(Items.GOLD_INGOT, 8)));

        verifyStockRefreshIsolation(mainTree, partialStock, richStock);
        verifyStockRefreshIsolation(mainTree, richStock, emptyStock);

        // Randomized differential fuzzing: 200 trees x random inventories, modes, batches, actions.
        Item[] pool = {
            Items.IRON_INGOT, Items.GOLD_INGOT, Items.COPPER_INGOT, Items.COAL, Items.REDSTONE,
            Items.OAK_PLANKS, Items.SPRUCE_PLANKS, Items.STICK, Items.DIAMOND, Items.EMERALD
        };
        Random rng = new Random(20270101L);
        RecipeTree.BranchAction[] actions = {null, null, RecipeTree.BranchAction.FOLD_COMPLETE, RecipeTree.BranchAction.SHOW_MISSING};
        for (int i = 0; i < 200; i++) {
            RecipeTreeNode tree = buildRandomTree(rng, pool);
            List<ItemStack> stock = new ArrayList<>();
            for (Item item : pool) {
                if (rng.nextInt(3) == 0) stock.add(stack(item, 1 + rng.nextInt(16)));
            }
            if (rng.nextBoolean()) stock.add(damagedHammer(rng.nextInt(10)));
            if (rng.nextInt(3) == 0) stock.add(damagedHammer(rng.nextInt(10)));
            if (rng.nextBoolean()) stock.add(stack(press, 1 + rng.nextInt(2)));
            PlannerAmount batches = PlannerAmount.of(1 + rng.nextInt(5));
            boolean craftMode = rng.nextBoolean();
            RecipeTree.BranchAction action = actions[rng.nextInt(actions.length)];
            verify("fuzz-" + i, tree, batches, craftMode, action, stock);
        }

        System.out.println("Incremental inventory analysis differential checks passed (212 cases + stock isolation)");
        runAnalysisBenchmark(pool);
    }
}
