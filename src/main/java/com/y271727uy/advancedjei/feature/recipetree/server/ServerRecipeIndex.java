package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.computatio.api.multisetindex.FeatureMultiset;
import com.y271727uy.computatio.api.multisetindex.MultisetIndex;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import java.util.*;

// Shared on the logical server. Inventory and route decisions never enter this cache.
final class ServerRecipeIndex {
    private static final int MIN_INDEXED_RECIPES = 4;
    private static ServerRecipeIndex current;
    private final RecipeManager manager;
    private final Iterator<Recipe<?>> pending;
    private final Map<Item, List<Recipe<?>>> byOutput = new HashMap<>();
    private final Map<Item, Optional<DirectRecipeIndex>> directIndexes = new HashMap<>();
    private int lastTick = -1;

    private ServerRecipeIndex(RecipeManager manager) {
        this.manager = manager;
        List<Recipe<?>> relevant = new ArrayList<>();
        relevant.addAll(manager.getAllRecipesFor(RecipeType.CRAFTING));
        relevant.addAll(manager.getAllRecipesFor(RecipeType.SMELTING));
        relevant.addAll(manager.getAllRecipesFor(RecipeType.BLASTING));
        relevant.addAll(manager.getAllRecipesFor(RecipeType.SMOKING));
        relevant.addAll(manager.getAllRecipesFor(RecipeType.CAMPFIRE_COOKING));
        pending = relevant.iterator();
    }

    static void reset() {
        current = null;
    }

    static ServerRecipeIndex get(ServerPlayer player) {
        var manager = player.serverLevel().getRecipeManager();
        if (current == null || manager != current.manager) current = new ServerRecipeIndex(manager);
        return current;
    }

    boolean ready(ServerPlayer player) {
        int tick = player.serverLevel().getServer().getTickCount();
        if (lastTick != tick) {
            lastTick = tick;
            for (int i = 0; i < 1024 && pending.hasNext(); i++) {
                var recipe = pending.next();
                if (!(recipe instanceof ShapedRecipe || recipe instanceof ShapelessRecipe
                    || recipe instanceof AbstractCookingRecipe) || recipe.isSpecial()) continue;
                ItemStack output = recipe.getResultItem(player.serverLevel().registryAccess());
                if (!output.isEmpty()) byOutput.computeIfAbsent(output.getItem(), k -> new ArrayList<>()).add(recipe);
            }
        }
        return !pending.hasNext();
    }

    List<Recipe<?>> producing(Item item) {
        return byOutput.getOrDefault(item, List.of());
    }

    /** Returns the subset of recipes producing {@code item} whose exact-item inputs are all in stock, or null if unindexed. */
    Set<Recipe<?>> directReady(Item item, Map<Item, List<ItemStack>> stockByItem) {
        List<Recipe<?>> recipes = byOutput.get(item);
        if (recipes == null || recipes.size() < MIN_INDEXED_RECIPES) {
            return null;
        }
        Optional<DirectRecipeIndex> cached = directIndexes.computeIfAbsent(
            item,
            ignored -> Optional.ofNullable(DirectRecipeIndex.build(recipes))
        );
        return cached.isPresent() ? cached.get().ready(stockByItem) : null;
    }

    private static final class DirectRecipeIndex {
        private final MultisetIndex<Recipe<?>> index;
        private final Item[] items;

        private DirectRecipeIndex(MultisetIndex<Recipe<?>> index, Item[] items) {
            this.index = index;
            this.items = items;
        }

        private static DirectRecipeIndex build(List<Recipe<?>> recipes) {
            Reference2IntOpenHashMap<Item> ids = new Reference2IntOpenHashMap<>();
            ids.defaultReturnValue(-1);
            List<Item> items = new ArrayList<>();
            Map<Recipe<?>, FeatureMultiset> features = new IdentityHashMap<>(recipes.size() * 2);
            for (Recipe<?> recipe : recipes) {
                FeatureMultiset multiset = new FeatureMultiset();
                for (Ingredient ingredient : recipe.getIngredients()) {
                    if (ingredient.isEmpty() || !ingredient.isSimple()) continue;
                    ItemStack[] stacks = ingredient.getItems();
                    if (stacks.length != 1 || stacks[0].isEmpty()) continue;
                    Item required = stacks[0].getItem();
                    int id = ids.getInt(required);
                    if (id < 0) {
                        id = items.size();
                        ids.put(required, id);
                        items.add(required);
                    }
                    multiset.add(id, 1L);
                }
                features.put(recipe, multiset);
            }
            if (items.isEmpty()) {
                return null;
            }
            MultisetIndex<Recipe<?>> built = MultisetIndex.build(recipes, features::get);
            if (built.indexedSize() == 0) {
                return null;
            }
            return new DirectRecipeIndex(built, items.toArray(Item[]::new));
        }

        private Set<Recipe<?>> ready(Map<Item, List<ItemStack>> stockByItem) {
            FeatureMultiset stock = new FeatureMultiset(items.length);
            for (int id = 0; id < items.length; id++) {
                List<ItemStack> bucket = stockByItem.get(items[id]);
                if (bucket == null || bucket.isEmpty()) continue;
                long total = 0L;
                for (ItemStack stack : bucket) total += stack.getCount();
                if (total > 0L) stock.set(id, total);
            }
            List<Recipe<?>> matches = index.findAll(stock, recipe -> true);
            if (matches.isEmpty()) return Set.of();
            Set<Recipe<?>> set = Collections.newSetFromMap(new IdentityHashMap<>(matches.size() * 2));
            set.addAll(matches);
            return set;
        }
    }
}
