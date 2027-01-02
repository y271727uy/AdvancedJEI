package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.advancedjei.feature.recipetree.core.model.Analysis;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Progress;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTreeNode;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import mezz.jei.api.recipe.category.IRecipeCategory;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Derived from one analysis, including branches folded out of the canvas. */
final class RecipeTreeStats {
    enum Section {
        CATEGORIES, INPUTS, MISSING, STOCK, OUTPUTS, LEFTOVERS, PLAN, PENDING, READY
    }

    // Material quantities are in items or mB. Recipe and category rows count operations.
    record Entry(ItemStack stack, IRecipeCategory<?> category, PlannerAmount amount) {}

    final Map<Section, Map<String, Entry>> sections = new EnumMap<>(Section.class);
    final Map<String, List<RecipeTreeNode>> matches = new LinkedHashMap<>();
    final Map<String, Integer> recipeCounts = new LinkedHashMap<>();
    final Map<String, Set<RecipeSnapshot>> outputSources = new LinkedHashMap<>();
    final Set<String> recipes = new HashSet<>();
    PlannerAmount total = PlannerAmount.ZERO;

    RecipeTreeStats(RecipeTree tree, Analysis analysis) {
        for (Section section : Section.values()) sections.put(section, new LinkedHashMap<>());
        int index = 0;
        var toolCosts = tree.craftingMode() ? tree.toolCosts() : null;
        for (var cost : analysis.costs()) {
            var required = toolCosts == null ? cost.required() : cost.required().subtract(toolCosts.get(index));
            // Different sets of alternatives may have the same representative stack.
            String key = Integer.toString(index++);
            add(Section.INPUTS, key, cost.stack(), null, TreeStacks.mapAmount(cost.stack(), required));
            if (tree.craftingMode()) {
                add(Section.MISSING, key, cost.stack(), null, TreeStacks.mapAmount(cost.stack(), cost.missing()));
                if (required.signum() > 0) add(Section.STOCK, key, cost.stack(), null, PlannerAmount.of(cost.supplied()));
            }
        }
        for (var cost : analysis.leftovers()) {
            add(Section.LEFTOVERS, IngredientKeys.ingredientKey(cost.stack()), cost.stack(), null,
                TreeStacks.mapAmount(cost.stack(), cost.required()));
        }
        visit(tree.root(), tree.craftingMode());
    }

    private void visit(RecipeTreeNode node, boolean inventory) {
        var recipe = node.recipe();
        // Nothing of a tool at hand has to be made, so its machines and materials do not count either.
        if (recipe == null || inventory && node.toolCovered()) return;
        var count = node.crafts();
        String key = recipe.ref().key();
        var category = recipe.ref().category();
        String type = category.getRecipeType().getUid().toString();
        if (count.signum() > 0) {
            if (recipes.add(key)) recipeCounts.merge(type, 1, Integer::sum);
            total = total.add(count);
            matches.computeIfAbsent(type, ignored -> new ArrayList<>()).add(node);
            add(Section.CATEGORIES, type, ItemStack.EMPTY, category, count);
            add(Section.PLAN, key, node.stack(), category, count);
            for (var output : recipe.outputsFor(node.ingredientKey())) {
                String outputKey = IngredientKeys.ingredientKey(output);
                outputSources.computeIfAbsent(outputKey, ignored -> new LinkedHashSet<>()).add(recipe);
                add(Section.OUTPUTS, outputKey, output, null,
                    TreeStacks.mapAmount(output, count.multiply(output.getCount())));
            }
        }
        if (inventory && !node.children().isEmpty() && node.remaining().signum() > 0) {
            // Template duplication already records copies, excluding the seed template.
            var pending = node.duplicatesTemplate() ? node.remaining()
                : node.remaining().ceilDiv(PlannerAmount.of(Math.max(1, recipe.outputAmount(node.ingredientKey()))));
            add(Section.PENDING, key, node.stack(), category, pending);
            // Only count whole steps whose direct inputs were allocated by the planner.
            if (node.children().stream().allMatch(child -> child.progress() == Progress.COMPLETED)) {
                add(Section.READY, key, node.stack(), category, pending);
            }
        }
        for (var child : node.children()) visit(child, inventory);
    }

    private void add(Section section, String key, ItemStack stack, IRecipeCategory<?> category, PlannerAmount amount) {
        if (amount.signum() <= 0) return;
        sections.get(section).merge(key, new Entry(stack, category, amount),
            (a, b) -> new Entry(a.stack(), a.category(), a.amount().add(b.amount())));
    }
}
