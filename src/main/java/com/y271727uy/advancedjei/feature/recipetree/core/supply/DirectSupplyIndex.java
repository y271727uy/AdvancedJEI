package com.y271727uy.advancedjei.feature.recipetree.core.supply;

import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeInput;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import com.y271727uy.computatio.api.multisetindex.FeatureMultiset;
import com.y271727uy.computatio.api.multisetindex.MultisetIndex;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DirectSupplyIndex {
    static final int MIN_RECIPES = 4;

    private final List<RecipeSnapshot> recipes;
    private final MultisetIndex<RecipeSnapshot> index;
    private final String[] keys;

    private DirectSupplyIndex(List<RecipeSnapshot> recipes, MultisetIndex<RecipeSnapshot> index, String[] keys) {
        this.recipes = recipes;
        this.index = index;
        this.keys = keys;
    }

    static DirectSupplyIndex build(List<RecipeSnapshot> recipes) {
        if (recipes.size() < MIN_RECIPES) {
            return null;
        }
        Object2IntOpenHashMap<String> ids = new Object2IntOpenHashMap<>();
        ids.defaultReturnValue(-1);
        List<String> keys = new ArrayList<>();
        Map<RecipeSnapshot, FeatureMultiset> features = new IdentityHashMap<>();
        for (RecipeSnapshot recipe : recipes) {
            FeatureMultiset multiset = new FeatureMultiset();
            for (RecipeInput input : recipe.inputs()) {
                if (input.alternatives().size() != 1) {
                    continue;
                }
                ItemStack stack = input.alternatives().get(0);
                long amount = TreeStacks.mapAmount(stack, Math.max(1, stack.getCount()));
                if (amount <= 0) {
                    continue;
                }
                String key = IngredientKeys.ingredientKey(stack);
                int id = ids.getInt(key);
                if (id < 0) {
                    id = keys.size();
                    ids.put(key, id);
                    keys.add(key);
                }
                multiset.add(id, amount);
            }
            features.put(recipe, multiset);
        }
        MultisetIndex<RecipeSnapshot> index = MultisetIndex.build(recipes, features::get);
        if (index.indexedSize() == 0) {
            return null;
        }
        return new DirectSupplyIndex(recipes, index, keys.toArray(String[]::new));
    }

    List<RecipeSnapshot> possible(Map<String, Long> available) {
        return possible(available, null);
    }

    List<RecipeSnapshot> possible(Map<String, Long> available, String excludedKey) {
        FeatureMultiset stock = new FeatureMultiset(keys.length);
        for (int id = 0; id < keys.length; id++) {
            String key = keys[id];
            if (excludedKey != null && excludedKey.equals(key)) {
                continue;
            }
            long amount = available.getOrDefault(key, 0L);
            if (amount > 0) {
                stock.set(id, amount);
            }
        }
        List<RecipeSnapshot> matches = index.findAll(stock, recipe -> true);
        if (matches.size() <= 1) {
            return matches;
        }
        if (matches.size() == recipes.size()) {
            return recipes;
        }
        Set<RecipeSnapshot> kept = Collections.newSetFromMap(new IdentityHashMap<>(matches.size() * 2));
        kept.addAll(matches);
        List<RecipeSnapshot> ordered = new ArrayList<>(matches.size());
        for (RecipeSnapshot recipe : recipes) {
            if (kept.contains(recipe)) {
                ordered.add(recipe);
            }
        }
        return ordered;
    }
}
