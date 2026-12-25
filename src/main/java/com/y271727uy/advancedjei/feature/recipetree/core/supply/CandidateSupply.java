package com.y271727uy.advancedjei.feature.recipetree.core.supply;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.computatio.api.math.SafeMath;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.ToolUses;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeInput;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.core.util.RecipeTreeOutputChoices;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.defaults.RecipeTreeDefaults;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import mezz.jei.api.constants.RecipeTypes;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.ItemStack;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class CandidateSupply {
    private CandidateSupply() {
    }

    public static final int MAX_CANDIDATE_SEARCH_DEPTH = 12;
    static final int MAX_CANDIDATE_SEARCH_VISITS = 4096;
    private static final Map<String, List<RecipeSnapshot>> WORKBENCH_RECIPE_CACHE = new HashMap<>();
    private static final Map<String, Optional<DirectSupplyIndex>> DIRECT_SUPPLY_INDEX_CACHE = new HashMap<>();
    private static CandidateContext cachedCandidateContext;
    private static Object cachedCandidateMenu;
    private static long cachedCandidateGameTime = Long.MIN_VALUE;

    static void invalidateContext() {
        cachedCandidateContext = null;
    }

    public static void invalidateRecipes() {
        WORKBENCH_RECIPE_CACHE.clear();
        DIRECT_SUPPLY_INDEX_CACHE.clear();
        cachedCandidateContext = null;
    }

    public static void clear() {
        WORKBENCH_RECIPE_CACHE.clear();
        DIRECT_SUPPLY_INDEX_CACHE.clear();
        cachedCandidateContext = null;
        cachedCandidateMenu = null;
        cachedCandidateGameTime = Long.MIN_VALUE;
    }

    static List<RecipeSnapshot> stockCandidates(
        String key,
        List<RecipeSnapshot> recipes,
        Map<String, Long> stock,
        String excludedKey
    ) {
        if (recipes.size() < DirectSupplyIndex.MIN_RECIPES) {
            return recipes;
        }
        Optional<DirectSupplyIndex> cached = DIRECT_SUPPLY_INDEX_CACHE.computeIfAbsent(
            key,
            ignored -> Optional.ofNullable(DirectSupplyIndex.build(recipes))
        );
        return cached.isPresent() ? cached.get().possible(stock, excludedKey) : recipes;
    }

    public static CandidateContext candidateContext() {
        var menu = TreeInventory.activeMenu();
        long gameTime = RecipeTree.analysisGameTime();
        if (cachedCandidateContext != null
            && cachedCandidateMenu == menu
            && cachedCandidateGameTime == gameTime) {
            return cachedCandidateContext;
        }
        CandidateContext context = new CandidateContext(TreeInventory.playerInventoryAmounts(), WORKBENCH_RECIPE_CACHE);
        cachedCandidateContext = context;
        cachedCandidateMenu = menu;
        cachedCandidateGameTime = gameTime;
        return context;
    }

    /**
     * Finds the first candidate that is directly in the inventory or can be
     * supplied by recursively crafting its inputs. Direct inventory matches
     * always win over recursively craftable candidates, while candidate order
     * remains stable for ties.
     * Resolves a candidate using inventory and, when requested, its recursive
     * recipe dependencies. The recursive path is reserved for recipe-tree
     * inputs/default resolutions; callers handling a normal JEI recipe can
     * pass {@code false} and retain the direct-inventory behavior.
     */
    public static Optional<ItemStack> findCandidateWithSupply(
        Collection<ItemStack> candidates,
        boolean recursive
    ) {
        return findCandidateWithSupply(
            candidates,
            recursive,
            candidateContext(),
            new CandidateSearchBudget(),
            false, Set.of()
        );
    }

    public static Optional<ItemStack> findCandidateWithSupply(
        Collection<ItemStack> candidates,
        boolean recursive,
        CandidateContext context,
        CandidateSearchBudget budget,
        boolean includeBookmarkedSupply,
        Set<String> ancestors
    ) {
        if (candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }

        CandidateContext resolvedContext = context == null ? candidateContext() : context;
        Map<String, Long> available = resolvedContext.available;
        boolean hasValid = false;
        for (ItemStack candidate : candidates) {
            if (candidate == null || candidate.isEmpty()) {
                continue;
            }
            hasValid = true;
            if (availableAmount(available, IngredientKeys.ingredientKey(candidate))
                >= TreeStacks.requiredMapAmount(candidate)) {
                return Optional.of(TreeStacks.copyStack(candidate));
            }
        }
        if (!hasValid || !recursive) {
            return Optional.empty();
        }

        Map<String, List<RecipeSnapshot>> recipeCache = resolvedContext.recipeCache;
        CandidateSearchBudget searchBudget = budget == null ? new CandidateSearchBudget() : budget;
        Set<String> bookmarkedKeys = includeBookmarkedSupply
            ? RecipeTreeFavorites.bookmarkedIngredientKeys()
            : Set.of();
        for (ItemStack candidate : candidates) {
            if (candidate == null || candidate.isEmpty()) {
                continue;
            }
            Map<String, Long> trial = new LinkedHashMap<>(available);
            if (canSupplyCandidate(
                candidate,
                IngredientKeys.ingredientKey(candidate),
                TreeStacks.requiredMapAmount(candidate),
                trial,
                new HashSet<>(ancestors),
                0,
                recipeCache,
                searchBudget,
                bookmarkedKeys
            )) {
                return Optional.of(TreeStacks.copyStack(candidate));
            }
            if (searchBudget.exhausted()) {
                break;
            }
        }
        return Optional.empty();
    }

    public static List<RecipeSnapshot> workbenchRecipes(ItemStack target) {
        String key = IngredientKeys.ingredientKey(target);
        return RecipeLookup.candidates(target).stream()
            .filter(ref -> RecipeTypes.CRAFTING.equals(ref.category().getRecipeType()))
            .filter(ref -> ref.recipe() instanceof CraftingRecipe recipe && !recipe.isSpecial())
            .filter(RecipeTreeDefaults::allowsAutomaticRecipe)
            .map(RecipeLookup::snapshot)
            .filter(recipe -> recipe != null && recipe.canExpand() && !recipe.unsupportedInputs()
                && recipe.produces(key) && recipe.outputSlots().size() == 1)
            .filter(recipe -> recipe.inputs().stream().noneMatch(input -> input.alternatives().stream()
                .anyMatch(stack -> key.equals(IngredientKeys.ingredientKey(stack)))))
            .toList();
    }

    /**
     * Test whether a candidate can be supplied from the inventory or by any
     * recipe chain. This is used for unlocked candidate display and transfer;
     * it never changes the tree's recipe defaults or stores a resolution.
     */
    private static boolean canSupplyCandidate(
        ItemStack wanted,
        String key,
        long required,
        Map<String, Long> available,
        Set<String> active,
        int depth,
        Map<String, List<RecipeSnapshot>> recipeCache,
        CandidateSearchBudget budget,
        Set<String> bookmarkedKeys
    ) {
        if (budget == null || !budget.visit()) {
            return false;
        }
        if (wanted == null || wanted.isEmpty()) {
            return true;
        }
        // Bookmarks participate only in candidate resolution.  They are not
        // added to the inventory map, so they still appear as missing costs;
        // this merely lets recursive matching follow a bookmarked log through
        // its plank/stick/etc. recipes in the same way as an owned item.
        if (bookmarkedKeys != null && bookmarkedKeys.contains(key)) {
            return true;
        }
        long present = availableAmount(available, key);
        if (present >= required) {
            setAvailable(available, key, present - required);
            return true;
        }
        if (depth >= MAX_CANDIDATE_SEARCH_DEPTH || !active.add(key)) {
            return false;
        }

        List<RecipeSnapshot> recipes = recipeCache.computeIfAbsent(key, ignored -> workbenchRecipes(wanted));
        if (recipes.isEmpty()) {
            active.remove(key);
            return false;
        }
        long missing = required - present;
        List<RecipeSnapshot> candidateRecipes = (depth + 1 >= MAX_CANDIDATE_SEARCH_DEPTH
            && (bookmarkedKeys == null || bookmarkedKeys.isEmpty()))
            ? stockCandidates(key, recipes, available, key)
            : recipes;
        if (candidateRecipes.isEmpty()) {
            active.remove(key);
            return false;
        }
        Map<String, Long> base = new LinkedHashMap<>(available);
        setAvailable(base, key, 0);
        for (RecipeSnapshot recipe : candidateRecipes) {
            if (!budget.visit()) break;
            if (supplyRecipe(recipe, key, missing, base, active, depth, recipeCache, budget, bookmarkedKeys)) {
                available.clear();
                available.putAll(base);
                active.remove(key);
                return true;
            }
        }
        active.remove(key);
        return false;
    }

    public static boolean supplyRecipe(RecipeSnapshot recipe, String key, long missing,
                                        Map<String, Long> available, Set<String> active, int depth,
                                        Map<String, List<RecipeSnapshot>> cache, CandidateSearchBudget budget,
                                        Set<String> bookmarks) {
        long crafts = SafeMath.ceilDiv(missing, Math.max(1, recipeOutputSupplyAmount(recipe, key)));
        Map<String, Long> branch = new LinkedHashMap<>(available);
        for (RecipeInput input : recipe.inputs()) {
            List<ItemStack> alternatives = input.alternatives();
            int altCount = alternatives.size();
            String[] altKeys = new String[altCount];
            long[] altAmounts = new long[altCount];
            for (int i = 0; i < altCount; i++) {
                ItemStack alt = alternatives.get(i);
                altKeys[i] = IngredientKeys.ingredientKey(alt);
                var wear = ToolUses.wear(recipe, alt);
                long count = wear == null ? SafeMath.saturatingMultiply(alt.getCount(), crafts)
                    : ToolUses.tools(wear, alt, alt.getCount(), PlannerAmount.of(crafts)).longValueSaturated();
                altAmounts[i] = TreeStacks.mapAmount(alt, count);
            }
            boolean supplied = false;
            // Prefer a stack already in the inventory over making an equivalent one.
            for (int pass = 0; pass < 2 && !supplied; pass++) {
                for (int i = 0; i < altCount; i++) {
                    boolean stocked = availableAmount(branch, altKeys[i]) >= altAmounts[i];
                    if (stocked != (pass == 0)) continue;
                    if (!budget.visit()) return false;
                    if (canSupplyCandidate(alternatives.get(i), altKeys[i], altAmounts[i], branch, active,
                        depth + 1, cache, budget, bookmarks)) {
                        supplied = true;
                        break;
                    }
                }
            }
            if (!supplied) return false;
        }
        for (ItemStack output : recipe.outputsFor(key)) {
            addAvailable(branch, output, SafeMath.saturatingMultiply(output.getCount(), crafts));
        }
        if (availableAmount(branch, key) < missing) return false;
        consumeAvailable(branch, key, missing);
        available.clear();
        available.putAll(branch);
        return true;
    }

    private static long recipeOutputSupplyAmount(RecipeSnapshot recipe, String key) {
        if (recipe == null) {
            return 1L;
        }
        return RecipeTreeOutputChoices.amount(recipe.outputSlots(), key, IngredientKeys::ingredientKey,
            output -> TreeStacks.mapAmount(output, output.getCount()));
    }

    public static long availableAmount(Map<String, Long> available, String key) {
        return available.getOrDefault(key, 0L);
    }

    public static void setAvailable(Map<String, Long> available, String key, long amount) {
        if (amount <= 0) {
            available.remove(key);
        } else {
            available.put(key, amount);
        }
    }

    private static void addAvailable(Map<String, Long> available, ItemStack stack, long amount) {
        if (stack == null || stack.isEmpty() || amount <= 0) {
            return;
        }
        String key = IngredientKeys.ingredientKey(stack);
        setAvailable(available, key, SafeMath.saturatingAdd(
            availableAmount(available, key),
            TreeStacks.mapAmount(stack, amount)
        ));
        if (FluidRecipeIntegration.fluidKey(stack).isEmpty()) {
            FluidRecipeIntegration.fluidRepresentation(stack).ifPresent(fluid -> {
                String fluidKey = IngredientKeys.ingredientKey(fluid);
                setAvailable(available, fluidKey, SafeMath.saturatingAdd(
                    availableAmount(available, fluidKey),
                    TreeStacks.mapAmount(fluid, amount)
                ));
            });
        }
    }

    private static void consumeAvailable(Map<String, Long> available, String key, long amount) {
        if (amount <= 0) {
            return;
        }
        setAvailable(available, key, Math.max(0, availableAmount(available, key) - amount));
    }
}
