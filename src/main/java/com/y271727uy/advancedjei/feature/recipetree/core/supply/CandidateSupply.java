package com.y271727uy.advancedjei.feature.recipetree.core.supply;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.computatio.api.math.SafeMath;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.ToolUses;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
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

    static List<RecipeSnapshot> stockCandidates(
        String key,
        List<RecipeSnapshot> recipes,
        SupplySearch.Ledger ledger,
        String excludedKey
    ) {
        if (recipes.size() < DirectSupplyIndex.MIN_RECIPES) {
            return recipes;
        }
        Optional<DirectSupplyIndex> cached = DIRECT_SUPPLY_INDEX_CACHE.computeIfAbsent(
            key,
            ignored -> Optional.ofNullable(DirectSupplyIndex.build(recipes))
        );
        return cached.isPresent() ? cached.get().possible(ledger, excludedKey) : recipes;
    }

    public static CandidateContext candidateContext() {
        var open = TreeInventory.activeMenu();
        long tick = RecipeTree.analysisGameTime();
        if (cachedCandidateContext == null || tick != cachedCandidateGameTime || open != cachedCandidateMenu) {
            var amounts = TreeInventory.playerInventoryAmounts();
            cachedCandidateContext = new CandidateContext(amounts, WORKBENCH_RECIPE_CACHE);
            cachedCandidateGameTime = tick;
            cachedCandidateMenu = open;
        }
        return cachedCandidateContext;
    }

    public static Optional<ItemStack> findCandidateWithSupply(Collection<ItemStack> options, boolean recursive) {
        return findCandidateWithSupply(options, recursive, candidateContext(), null, false, Set.of());
    }

    private record Demand(ItemStack item, String id, long amount) {
        Demand(ItemStack item) {
            this(item, IngredientKeys.ingredientKey(item), TreeStacks.requiredMapAmount(item));
        }
    }

    public static Optional<ItemStack> findCandidateWithSupply(Collection<ItemStack> options, boolean recursive,
            CandidateContext context, CandidateSearchBudget budget, boolean includeBookmarkedSupply,
            Set<String> ancestors) {
        if (options == null || options.isEmpty()) return Optional.empty();
        var state = context != null ? context : candidateContext();
        // Keep JEI order within each pass. A later stocked alternative beats any crafted one.
        var pending = recursive ? new java.util.ArrayList<Demand>() : null;
        for (var item : options) {
            if (item == null || item.isEmpty()) continue;
            var need = new Demand(item);
            if (availableAmount(state.available, need.id) >= need.amount) {
                return Optional.of(TreeStacks.copyStack(item));
            }
            if (recursive) pending.add(need);
        }
        if (!recursive || pending.isEmpty()) return Optional.empty();

        var limits = budget != null ? budget : new CandidateSearchBudget();
        var saved = includeBookmarkedSupply ? RecipeTreeFavorites.bookmarkedIngredientKeys() : Set.<String>of();
        var failures = state.failureCache(saved);
        var recipes = adapter(state.recipeCache);
        var stock = new SupplySearch.Ledger(state.available);
        var path = ancestors != null ? ancestors : Set.<String>of();
        for (var need : pending) {
            int before = stock.checkpoint();
            boolean possible = SupplySearch.canSupply(need.item, need.id, need.amount, stock, path, 0,
                MAX_CANDIDATE_SEARCH_DEPTH, recipes, limits, saved, failures);
            if (possible) return Optional.of(TreeStacks.copyStack(need.item));
            stock.rollback(before);
            if (limits.exhausted()) break;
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

    private static SupplySearch.Adapter<RecipeSnapshot, ItemStack> adapter(
        Map<String, List<RecipeSnapshot>> recipeCache
    ) {
        return new SupplySearch.Adapter<>() {
            @Override
            public boolean isEmpty(ItemStack item) {
                return item == null || item.isEmpty();
            }

            @Override
            public String keyOf(ItemStack item) {
                return IngredientKeys.ingredientKey(item);
            }

            @Override
            public List<RecipeSnapshot> recipesFor(ItemStack wanted, String key) {
                return recipeCache.computeIfAbsent(key, ignored -> workbenchRecipes(wanted));
            }

            @Override
            public List<RecipeSnapshot> directStockRecipes(
                String key,
                List<RecipeSnapshot> recipes,
                SupplySearch.Ledger ledger,
                String excludedKey
            ) {
                return stockCandidates(key, recipes, ledger, excludedKey);
            }

            @Override
            public long outputAmountFor(RecipeSnapshot recipe, String key) {
                return recipeOutputSupplyAmount(recipe, key);
            }

            @Override
            public int inputCount(RecipeSnapshot recipe) {
                return recipe.inputs().size();
            }

            @Override
            public List<ItemStack> inputAlternatives(RecipeSnapshot recipe, int inputIndex) {
                return recipe.inputs().get(inputIndex).alternatives();
            }

            @Override
            public long requiredAmount(RecipeSnapshot recipe, ItemStack alternative, long crafts) {
                var wear = ToolUses.wear(recipe, alternative);
                long count = wear == null
                    ? SafeMath.saturatingMultiply(alternative.getCount(), crafts)
                    : ToolUses.tools(wear, alternative, alternative.getCount(), PlannerAmount.of(crafts))
                        .longValueSaturated();
                return TreeStacks.mapAmount(alternative, count);
            }

            @Override
            public void creditOutputs(RecipeSnapshot recipe, String key, long crafts, SupplySearch.Ledger ledger) {
                for (ItemStack output : recipe.outputsFor(key)) {
                    addLedger(ledger, output, SafeMath.saturatingMultiply(output.getCount(), crafts));
                }
            }
        };
    }

    public static boolean supplyRecipe(
        RecipeSnapshot recipe,
        String key,
        long missing,
        CandidateContext context,
        Set<String> active,
        int depth,
        CandidateSearchBudget budget,
        Set<String> bookmarks
    ) {
        CandidateContext resolvedContext = context == null ? candidateContext() : context;
        SupplySearch.Ledger ledger = new SupplySearch.Ledger(resolvedContext.available);
        ledger.set(key, 0L);
        return SupplySearch.supplyRecipe(
            recipe,
            key,
            missing,
            ledger,
            active == null ? Set.of() : active,
            depth,
            MAX_CANDIDATE_SEARCH_DEPTH,
            adapter(resolvedContext.recipeCache),
            budget,
            bookmarks,
            resolvedContext.failureCache(bookmarks)
        );
    }

    public static boolean supplyRecipe(RecipeSnapshot recipe, String key, long missing,
                                        Map<String, Long> available, Set<String> active, int depth,
                                        Map<String, List<RecipeSnapshot>> cache, CandidateSearchBudget budget,
                                        Set<String> bookmarks) {
        SupplySearch.Ledger ledger = new SupplySearch.Ledger(available);
        boolean ok = SupplySearch.supplyRecipe(
            recipe,
            key,
            missing,
            ledger,
            active == null ? Set.of() : active,
            depth,
            MAX_CANDIDATE_SEARCH_DEPTH,
            adapter(cache),
            budget,
            bookmarks,
            null
        );
        if (ok) {
            available.clear();
            available.putAll(ledger.snapshot());
        }
        return ok;
    }

    private static void addLedger(SupplySearch.Ledger ledger, ItemStack stack, long amount) {
        if (stack == null || stack.isEmpty() || amount <= 0) {
            return;
        }
        String key = IngredientKeys.ingredientKey(stack);
        ledger.add(key, TreeStacks.mapAmount(stack, amount));
        if (FluidRecipeIntegration.fluidKey(stack).isEmpty()) {
            FluidRecipeIntegration.fluidRepresentation(stack).ifPresent(fluid ->
                ledger.add(IngredientKeys.ingredientKey(fluid), TreeStacks.mapAmount(fluid, amount))
            );
        }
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
}
