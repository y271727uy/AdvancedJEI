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
import java.util.IdentityHashMap;
import java.util.List;
import java.util.TreeSet;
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
    private CandidateContext candidateContext;
    private CandidateSupply.RecipeScan scan;
    private long deadline;
    private final ExpansionBudget budget = new ExpansionBudget(Config.TREE_MAX_DEPTH.get(), Config.TREE_MAX_NODES.get());

    // Prototypes live only during this expansion. Never share a node's progress,
    // paths, feedback links or layout state between occurrences of a recipe.
    private record Prototype(RecipeTreeNode root, int descendants) {}
    private final Map<RecipeSnapshot, Prototype> prototypes = new IdentityHashMap<>();
    private final TreeSet<String> pinnedPaths;
    // A changed counter rules out caching every enclosing branch, but not siblings.
    private int contextDependent;

    private CandidateContext candidates() {
        if (candidateContext == null) {
            candidateContext = CandidateSupply.candidateContext();
            if (deadline != Long.MAX_VALUE) candidateContext = candidateContext.forExpansion();
        }
        return candidateContext;
    }

    boolean stockChanged() {
        return candidateContext != null && candidateContext.stockChanged();
    }

    public static void clearCaches() {
        REVERSIBLE_CONVERSION_CACHE.clear();
    }

    RecipeTreeExpander(Map<String, String> resolutions, Map<String, String> inputSelections, boolean manual) {
        this.resolutions = resolutions;
        this.inputSelections = inputSelections;
        this.pinnedPaths = new TreeSet<>(inputSelections.keySet());
        this.manual = manual;
    }

    private final java.util.ArrayDeque<Frame> stack = new java.util.ArrayDeque<>();

    private static final class Frame {
        final RecipeTreeNode node;
        final int depth, start, context;
        int index;
        SelectedInput selected;

        Frame(RecipeTreeNode node, int depth, int start, int context) {
            this.node = node;
            this.depth = depth;
            this.start = start;
            this.context = context;
        }
    }

    ExpansionBudget expand(RecipeTreeNode root) {
        begin(root);
        advance(Long.MAX_VALUE);
        return budget;
    }

    void begin(RecipeTreeNode root) {
        if (root.recipe() != null && budget.allows(0, inputCount(root.recipe()))) enter(root, 0);
    }

    ExpansionBudget advance(long deadline) {
        this.deadline = deadline;
        try {
            return resume(deadline);
        } catch (CandidateSearchBudget.Waiting waiting) {
            candidateBudget.retry();
            return null;
        }
    }

    private ExpansionBudget resume(long deadline) {
        if (!candidateBudget.beginFrame(deadline)) return null;
        while (!stack.isEmpty()) {
            if (System.nanoTime() >= deadline) return null;
            candidateBudget.checkpoint();
            step(stack.peek());
            if (scan != null || candidateBudget.waiting()) return null;
        }
        return budget;
    }

    private static int inputCount(RecipeSnapshot recipe) {
        int count = 0;
        for (var input : recipe.inputs()) if (!input.alternatives().isEmpty()) count++;
        return count;
    }

    private void enter(RecipeTreeNode node, int depth) {
        String path = node.path;
        RecipeSnapshot snapshot = node.recipe();
        if (snapshot == null || !snapshot.canExpand()) return;

        Prototype prototype = prototypes.get(snapshot);
        if (prototype != null && prototype.root.ingredientKey.equals(node.ingredientKey)
            && !hasPinnedInput(path) && compatible(prototype.root, depth)
            && budget.reserve(prototype.descendants)) {
            copyChildren(prototype.root, node);
            return;
        }

        int start = budget.used();
        if (!budget.reserve(inputCount(snapshot))) throw new IllegalStateException("Unreserved recipe inputs");
        int context = contextDependent;
        String recipeKey = snapshot.ref().key();
        ingredients.put(node.ingredientKey, node);
        recipes.put(recipeKey, node);

        stack.push(new Frame(node, depth, start, context));
    }

    // Suspend only before publishing a child. Ancestors and reservations stay live across frames.
    private void step(Frame frame) {
        var node = frame.node;
        var snapshot = node.recipe();
        int depth = frame.depth;
        String path = node.path;
        int inputIndex = frame.index;
        if (inputIndex == snapshot.inputs().size()) {
            stack.pop();
            recipes.remove(snapshot.ref().key());
            ingredients.remove(node.ingredientKey);
            if (depth > 0 && frame.context == contextDependent && budget.used() > frame.start) {
                prototypes.putIfAbsent(snapshot, new Prototype(node, budget.used() - frame.start));
            }
            return;
        }
        RecipeInput input = snapshot.inputs().get(inputIndex);
        if (input.alternatives().isEmpty()) {
            frame.index++;
            return;
        }
        String choiceKey = path + "/" + snapshot.ref().key() + "/" + inputIndex;
        if (frame.selected == null) {
            SelectedInput choice = selectInput(input, choiceKey);
            if (candidateBudget.waiting()) return;
            candidateBudget.selected();
            frame.selected = choice;
            if (input.alternatives().size() > 1 || inputSelections.containsKey(choiceKey)
                || depth + 1 >= budget.maxDepth) contextDependent++;
        }
        SelectedInput selected = frame.selected;
        ItemStack selectedStack = selected.stack();
        String key = IngredientKeys.ingredientKey(selectedStack);
        RecipeTreeNode feedback = ingredients.get(key);
        RecipeSnapshot childRecipe = feedback == null
            ? preferredRecipe(selectedStack, key) : null;
        if (scan != null || candidateBudget.waiting()) return;
        candidateBudget.selected();
        frame.index++;
        frame.selected = null;
        if (childRecipe != null) feedback = recipes.get(childRecipe.ref().key());
        if (feedback != null) childRecipe = null;
        if (childRecipe != null && !budget.allows(depth + 1, inputCount(childRecipe))) {
            childRecipe = null;
            contextDependent++;
        }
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
        if (feedback != null) {
            contextDependent++;
            child.expanded = false;
            if (!"".equals(resolutions.get(key)) && feedback.ingredientKey.equals(key)) {
                child.feedback = feedback;
            }
        } else if (childRecipe != null) {
            enter(child, depth + 1);
        }
    }

    private boolean hasPinnedInput(String path) {
        if (pinnedPaths.isEmpty()) return false;
        String prefix = path + "/";
        String first = pinnedPaths.ceiling(prefix);
        return first != null && first.startsWith(prefix);
    }

    // Only the external ancestors can differ. Internal paths were already checked
    // when the prototype was built. A new ancestor can turn an input into feedback.
    private boolean compatible(RecipeTreeNode source, int depth) {
        for (RecipeTreeNode child : source.children) {
            if (depth + 1 >= budget.maxDepth || ingredients.containsKey(child.ingredientKey)) return false;
            if (child.recipe != null && (recipes.containsKey(child.recipe.ref().key())
                || !compatible(child, depth + 1))) return false;
        }
        return true;
    }

    private static void copyChildren(RecipeTreeNode source, RecipeTreeNode target) {
        for (RecipeTreeNode child : source.children) {
            String choice = target.path + child.choiceKey.substring(source.path.length());
            RecipeTreeNode copy = new RecipeTreeNode(child.stack, child.recipe, child.alternatives, choice,
                choice + "/" + child.ingredientKey, child.inputSlotIndexes, child.explicitChoice);
            target.children.add(copy);
            copyChildren(child, copy);
        }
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
        // The only possible selection cannot change with stock or bookmarks. Do not
        // spend the shared search budget proving that this input can be supplied.
        if (input.alternatives().size() == 1) return new SelectedInput(input.first(), false);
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
        if (alternatives.size() == 1) return new SelectedInput(TreeStacks.copyStack(alternatives.get(0)), false);
        Optional<ItemStack> supplied = CandidateSupply.findCandidateWithSupply(alternatives, !manual, candidates(),
            candidateBudget, true, ingredients.keySet());
        if (candidateBudget.waiting()) return null;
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

    private static long singleInputAmount(RecipeSnapshot recipe) {
        long total = 0L;
        for (var slot : recipe.cycleInputs()) {
            if (slot.isEmpty()) continue;
            if (slot.size() != 1) return -1L;
            total += slot.get(0).amount();
        }
        return total;
    }

    private boolean returnsToAncestorConversion(RecipeSnapshot recipe) {
        if (!simpleConversion(recipe) || recipe.inputs().size() != 1) return false;
        var input = recipe.inputs().get(0);
        if (input.alternatives().size() != 1) return false;
        String key = IngredientKeys.ingredientKey(input.first());
        RecipeTreeNode ancestor = ingredients.get(key);
        return ancestor != null && inverse(recipe, ancestor.recipe());
    }

    private boolean skipAutoConversion(RecipeSnapshot recipe) {
        if (!simpleConversion(recipe) || recipe.inputs().size() != 1) return false;
        var input = recipe.inputs().get(0);
        if (input.alternatives().size() != 1) return false;
        ItemStack source = input.first();
        String key = IngredientKeys.ingredientKey(source);
        RecipeTreeNode ancestor = ingredients.get(key);
        if (ancestor != null && inverse(recipe, ancestor.recipe())) return true;
        // Packing conversions (e.g. 9 ingots -> 1 block) should still auto-expand into their
        // base materials; only unpacking (1 block -> 9 ingots) and 1:1 reversible swaps are skipped.
        long inputAmount = singleInputAmount(recipe);
        long outputAmount = recipe.cycleOutputs().get(0).get(0).amount();
        if (inputAmount > outputAmount) return false;
        String recipeKey = recipe.ref().key();
        Boolean cached = REVERSIBLE_CONVERSION_CACHE.get(recipeKey);
        if (cached != null) return cached;
        boolean reversible = hasReverseConversion(recipe, source);
        REVERSIBLE_CONVERSION_CACHE.put(recipeKey, reversible);
        return reversible;
    }

    private boolean hasReverseConversion(RecipeSnapshot forward, ItemStack source) {
        CycleMaterial product = forward.cycleOutputs().get(0).get(0);
        ItemStack productStack = forward.outputs().isEmpty() ? ItemStack.EMPTY : forward.outputs().get(0);
        boolean canPreFilter = !productStack.isEmpty() && FluidRecipeIntegration.fluidKey(productStack).isEmpty();
        for (RecipeRef ref : candidateBudget.candidates(source)) {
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
        if (recipes.containsKey(recipe.ref().key()) || skipAutoConversion(recipe)) return true;
        for (RecipeInput input : recipe.inputs()) {
            if (input.alternatives().stream().allMatch(stack -> ingredients.containsKey(IngredientKeys.ingredientKey(stack)))) {
                return true;
            }
        }
        return false;
    }

    private RecipeSnapshot preferredRecipe(ItemStack target, String key) {
        String fixed = resolutions.get(key);
        if ((manual && fixed == null) || "".equals(fixed)) return null;
        List<RecipeRef> choices = candidateBudget.candidates(target);
        RecipeRef preferred = fixed != null
            ? choices.stream().filter(ref -> fixed.equals(ref.key())).findFirst().orElse(null)
            : RecipeTreeFavorites.bookmarkedRecipe(target, choices)
                .orElseGet(() -> RecipeTreeDefaults.getPreferredRecipe(target, choices));
        if (preferred != null) {
            RecipeSnapshot selected = RecipeLookup.snapshot(preferred);
            if (selected != null && selected.produces(key)) {
                if (fixed != null || !returnsToAncestorConversion(selected)) return selected;
                contextDependent++;
            }
        }
        if (fixed != null || !Config.AUTO_EXPAND_CRAFTING.get()) return null;

        CandidateContext context = candidates();
        List<RecipeSnapshot> recipes = context.recipeCache.get(key);
        if (recipes == null) {
            if (scan == null) scan = new CandidateSupply.RecipeScan(key, choices);
            recipes = scan.advance(deadline);
            if (recipes == null) return null;
            context.recipeCache.put(key, recipes);
        }
        scan = null;
        var available = context.available;
        long missing = Math.max(1, TreeStacks.requiredMapAmount(target) - CandidateSupply.availableAmount(available, key));
        if (target.getItem() instanceof net.minecraft.world.item.SmithingTemplateItem) {
            var copies = RecipeLookup.candidateSnapshots(target).stream().filter(r -> r.duplicatesTemplate(key)
                && RecipeTreeDefaults.allowsAutomaticRecipe(r.ref())).limit(2).toList();
            if (copies.size() == 1) return copies.get(0);
        }
        if (recipes.size() == 1) {
            RecipeSnapshot only = recipes.get(0);
            if (!returnsToPath(only)) return only;
            contextDependent++;
            return null;
        }
        if (recipes.isEmpty()) return null;
        // A stock search depends on the ancestor exclusions and the remaining budget.
        contextDependent++;
        Set<String> ancestors = new HashSet<>(ingredients.keySet());
        ancestors.add(key);
        return CandidateSupply.selectRecipe(target, key, missing, context, ancestors, candidateBudget,
            this::returnsToPath).orElse(null);
    }

    private record SelectedInput(ItemStack stack, boolean explicit) {
    }
}
