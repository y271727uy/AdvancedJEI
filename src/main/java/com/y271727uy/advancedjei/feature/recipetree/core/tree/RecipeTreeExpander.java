package com.y271727uy.advancedjei.feature.recipetree.core.tree;

import com.y271727uy.advancedjei.feature.recipetree.core.supply.CandidateContext;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.CandidateSearchBudget;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.CandidateSupply;
import com.y271727uy.advancedjei.feature.recipetree.core.model.CycleMaterial;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeInput;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeRef;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import com.y271727uy.advancedjei.config.Config;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.defaults.RecipeTreeDefaults;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;

public final class RecipeTreeExpander {
    private static final Map<String, Boolean> REVERSIBLE_CONVERSION_CACHE = new HashMap<>();

    private final Map<String, String> resolutions;
    private final Map<String, String> inputSelections;
    private final boolean manual;
    private final Map<String, RecipeTreeNode> ingredients = new HashMap<>();
    private final Map<String, RecipeTreeNode> recipes = new HashMap<>();
    private final CandidateSearchBudget candidateBudget = new CandidateSearchBudget();
    private final CandidateContext candidateContext = CandidateSupply.candidateContext();
    private int count;

    public static void clearCaches() {
        REVERSIBLE_CONVERSION_CACHE.clear();
    }

    RecipeTreeExpander(Map<String, String> resolutions, Map<String, String> inputSelections, boolean manual) {
        this.resolutions = resolutions;
        this.inputSelections = inputSelections;
        this.manual = manual;
    }

    void expand(RecipeTreeNode root) {
        count = 1;
        expand(root, 0, "root");
    }

    private void expand(RecipeTreeNode node, int depth, String path) {
        RecipeSnapshot snapshot = node.recipe();
        if (snapshot == null || !snapshot.canExpand() || depth >= RecipeTree.MAX_DEPTH || count >= RecipeTree.MAX_NODES) {
            return;
        }

        String recipeKey = snapshot.ref().key();
        ingredients.put(node.ingredientKey, node);
        recipes.put(recipeKey, node);

        for (int inputIndex = 0; inputIndex < snapshot.inputs().size(); inputIndex++) {
            if (count >= RecipeTree.MAX_NODES) {
                break;
            }
            RecipeInput input = snapshot.inputs().get(inputIndex);
            if (input.alternatives().isEmpty()) {
                continue;
            }
            String choiceKey = path + "/" + snapshot.ref().key() + "/" + inputIndex;
            SelectedInput selected = selectInput(input, choiceKey);
            ItemStack selectedStack = selected.stack();
            String key = IngredientKeys.ingredientKey(selectedStack);
            RecipeTreeNode feedback = ingredients.get(key);
            RecipeSnapshot childRecipe = feedback == null && depth + 1 < RecipeTree.MAX_DEPTH
                ? preferredRecipe(selectedStack) : null;
            if (childRecipe != null) feedback = recipes.get(childRecipe.ref().key());
            if (feedback != null) childRecipe = null;
            String childPath = choiceKey + "/" + key;
            RecipeTreeNode child = new RecipeTreeNode(
                selectedStack,
                childRecipe,
                input.alternatives(),
                choiceKey,
                childPath,
                input.slotIndexes(),
                selected.explicit()
            );
            node.children.add(child);
            count++;
            if (feedback != null) {
                child.expanded = false;
                if (!"".equals(resolutions.get(key)) && feedback.ingredientKey.equals(key)) {
                    child.feedback = feedback;
                }
            } else if (childRecipe != null) {
                expand(child, depth + 1, childPath);
            }
        }
        recipes.remove(recipeKey);
        ingredients.remove(node.ingredientKey);
    }

    private SelectedInput selectInput(
        RecipeInput input,
        String choiceKey) {
        String selectedKey = inputSelections.get(choiceKey);
        if (selectedKey != null) {
            for (ItemStack alternative : input.alternatives()) {
                if (IngredientKeys.ingredientKey(alternative).equals(selectedKey)) {
                    return new SelectedInput(TreeStacks.copyStack(alternative), true);
                }
            }
            inputSelections.remove(choiceKey);
        }
        for (ItemStack variant : input.alternatives()) {
            String key = IngredientKeys.ingredientKey(variant);
            if (resolutions.containsKey(key) && !resolutions.get(key).isEmpty()) {
                return new SelectedInput(TreeStacks.copyStack(variant), false);
            }
        }

        List<ItemStack> alternatives = input.alternatives().stream()
            .filter(stack -> !ingredients.containsKey(IngredientKeys.ingredientKey(stack)))
            .toList();
        if (alternatives.isEmpty()) return new SelectedInput(input.first(), false);
        Optional<ItemStack> supplied = CandidateSupply.findCandidateWithSupply(alternatives, !manual, candidateContext,
            candidateBudget, true, ingredients.keySet());
        return supplied.or(() -> RecipeTreeFavorites.bookmarkedCandidate(alternatives))
            .map(stack -> new SelectedInput(stack, false))
            .orElseGet(() -> new SelectedInput(TreeStacks.copyStack(alternatives.get(0)), false));
    }

    private static boolean inverse(RecipeSnapshot forward, RecipeSnapshot reverse) {
        if (!simpleConversion(forward) || !simpleConversion(reverse)) return false;
        CycleMaterial product = forward.cycleOutputs().get(0).get(0);
        CycleMaterial source = reverse.cycleOutputs().get(0).get(0);
        return !product.key().equals(source.key())
            && consumesExactly(forward, source) && consumesExactly(reverse, product);
    }

    private static boolean simpleConversion(RecipeSnapshot recipe) {
        return recipe != null && recipe.cycleUnsupportedReason().isEmpty() && !recipe.unsupportedInputs()
            && recipe.cycleOutputs().size() == 1 && recipe.cycleOutputs().get(0).size() == 1;
    }

    private static boolean consumesExactly(RecipeSnapshot recipe, CycleMaterial expected) {
        long remaining = expected.amount();
        for (var slot : recipe.cycleInputs()) {
            if (slot.isEmpty()) continue;
            if (slot.size() != 1 || !slot.get(0).key().equals(expected.key())) return false;
            remaining -= slot.get(0).amount();
            if (remaining < 0) return false;
        }
        return remaining == 0;
    }

    private boolean skipConversion(RecipeSnapshot recipe) {
        if (!simpleConversion(recipe) || recipe.inputs().size() != 1) return false;
        var input = recipe.inputs().get(0);
        if (input.alternatives().size() != 1) return false;
        ItemStack source = input.first();
        String key = IngredientKeys.ingredientKey(source);
        RecipeTreeNode ancestor = ingredients.get(key);
        if (ancestor != null && inverse(recipe, ancestor.recipe())) return true;
        String recipeKey = recipe.ref().key();
        Boolean cached = REVERSIBLE_CONVERSION_CACHE.get(recipeKey);
        if (cached != null) return cached;
        boolean reversible = hasReverseConversion(recipe, source);
        REVERSIBLE_CONVERSION_CACHE.put(recipeKey, reversible);
        return reversible;
    }

    private static boolean hasReverseConversion(RecipeSnapshot forward, ItemStack source) {
        CycleMaterial product = forward.cycleOutputs().get(0).get(0);
        ItemStack productStack = forward.outputs().isEmpty() ? ItemStack.EMPTY : forward.outputs().get(0);
        boolean canPreFilter = !productStack.isEmpty() && FluidRecipeIntegration.fluidKey(productStack).isEmpty();
        for (RecipeRef ref : RecipeLookup.candidates(source)) {
            Object raw = ref.recipe();
            if (!(raw instanceof CraftingRecipe || raw instanceof StonecutterRecipe)) continue;
            if (canPreFilter && raw instanceof Recipe<?> mcRecipe && !mayConsumeOnly(mcRecipe, productStack, product.amount())) {
                continue;
            }
            RecipeSnapshot reverse = RecipeLookup.snapshot(ref);
            if (reverse != null && inverse(forward, reverse)) {
                return true;
            }
        }
        return false;
    }

    private static boolean mayConsumeOnly(Recipe<?> recipe, ItemStack product, long expectedCount) {
        int nonEmpty = 0;
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (ingredient.isEmpty()) continue;
            if (++nonEmpty > expectedCount || !ingredient.test(product)) return false;
        }
        return nonEmpty == expectedCount;
    }

    private boolean returnsToPath(RecipeSnapshot recipe) {
        if (recipes.containsKey(recipe.ref().key()) || skipConversion(recipe)) return true;
        for (RecipeInput input : recipe.inputs()) {
            if (input.alternatives().stream().allMatch(stack -> ingredients.containsKey(IngredientKeys.ingredientKey(stack)))) {
                return true;
            }
        }
        return false;
    }

    private RecipeSnapshot preferredRecipe(ItemStack target) {
        String key = IngredientKeys.ingredientKey(target);
        String fixed = resolutions.get(key);
        if ((manual && fixed == null) || "".equals(fixed)) return null;
        List<RecipeRef> choices = RecipeLookup.candidates(target);
        RecipeRef preferred = fixed != null
            ? choices.stream().filter(ref -> fixed.equals(ref.key())).findFirst().orElse(null)
            : RecipeTreeFavorites.bookmarkedRecipe(target, choices)
                .orElseGet(() -> RecipeTreeDefaults.getPreferredRecipe(target, choices));
        if (preferred != null) {
            RecipeSnapshot selected = RecipeLookup.snapshot(preferred);
            if (selected != null && selected.produces(key)
                    && (fixed != null || !skipConversion(selected))) return selected;
        }
        if (fixed != null || !Config.AUTO_EXPAND_CRAFTING.get()) return null;

        List<RecipeSnapshot> recipes = candidateContext.recipeCache
            .computeIfAbsent(key, ignored -> CandidateSupply.workbenchRecipes(target));
        var available = candidateContext.available;
        long missing = Math.max(1, TreeStacks.requiredMapAmount(target) - CandidateSupply.availableAmount(available, key));
        if (target.getItem() instanceof net.minecraft.world.item.SmithingTemplateItem) {
            var copies = RecipeLookup.candidateSnapshots(target).stream().filter(r -> r.duplicatesTemplate(key)
                && RecipeTreeDefaults.allowsAutomaticRecipe(r.ref())).limit(2).toList();
            if (copies.size() == 1) return copies.get(0);
        }
        if (recipes.size() == 1) {
            RecipeSnapshot only = recipes.get(0);
            return returnsToPath(only) ? null : only;
        }
        for (boolean recursive : new boolean[]{false, true}) {
            List<RecipeSnapshot> pass = recursive ? recipes
                : candidateContext.stockCandidates(key, recipes, available, key);
            for (RecipeSnapshot recipe : pass) {
                if (returnsToPath(recipe)) continue;
                if (!candidateBudget.visit()) return null;
                Map<String, Long> trial = new LinkedHashMap<>(available);
                CandidateSupply.setAvailable(trial, key, 0);
                Set<String> ancestors = new HashSet<>(ingredients.keySet());
                ancestors.add(key);
                if (CandidateSupply.supplyRecipe(recipe, key, missing, trial, ancestors,
                    recursive ? 0 : CandidateSupply.MAX_CANDIDATE_SEARCH_DEPTH, candidateContext.recipeCache,
                    candidateBudget, Set.of())) return recipe;
            }
        }
        return null;
    }

    private record SelectedInput(ItemStack stack, boolean explicit) {
    }
}
