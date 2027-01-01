package com.y271727uy.advancedjei.feature.recipetree.core.storage;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.y271727uy.advancedjei.config.Config;
import com.y271727uy.advancedjei.feature.bookmark.BookmarkGroup;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.Map;

import static com.y271727uy.advancedjei.feature.recipetree.core.storage.BookmarkGroupFile.flag;
import static com.y271727uy.advancedjei.feature.recipetree.core.storage.BookmarkGroupFile.string;

public final class BookmarkGroupStorage {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private BookmarkGroupStorage() {}

    public static java.util.concurrent.CompletableFuture<BookmarkGroupFile> loadAsync() {
        var path = Config.directory().resolve(Config.RECIPE_TREE_SESSION);
        return java.util.concurrent.CompletableFuture.supplyAsync(() -> BookmarkGroupFile.load(path));
    }

    public static JsonObject snapshot(BookmarkGroup group) {
        var tree = group.tree;
        var root = tree.root();
        var ref = root.recipe().ref();
        var data = new JsonObject();
        data.addProperty("id", group.id);
        data.addProperty("rows", group.rows);
        data.addProperty("collapsed", group.collapsed);
        data.addProperty("linked", group.linked);
        data.add("collapsedRecipes", GSON.toJsonTree(group.collapsedRecipes));
        data.addProperty("manual", tree.manual());
        data.addProperty("recipe", ref.key());
        data.addProperty("category", ref.category().getRecipeType().getUid().toString());
        data.addProperty("registry", ref.registryId());
        data.addProperty("output", root.ingredientKey());
        data.addProperty("count", root.stack().getCount());
        data.addProperty("batches", tree.batches().toBigInteger());
        data.addProperty("explicitOutput", root.explicitChoice());
        data.add("recipes", GSON.toJsonTree(tree.recipeChoices()));
        data.add("inputs", GSON.toJsonTree(tree.inputChoices()));
        if (!root.ingredientKey().startsWith("fluid:")) {
            data.addProperty("item", BuiltInRegistries.ITEM.getKey(root.stack().getItem()).toString());
        }
        return data;
    }

    public static RecipeTree.LookupJob beginRestore(JsonObject data) {
        String output = string(data, "output");
        String recipe = string(data, "recipe");
        String registry = string(data, "registry");
        String category = string(data, "category");
        String item = string(data, "item");
        if (output.isBlank() || recipe.isBlank()) return null;
        ItemStack lookup;
        if (output.startsWith("fluid:")) {
            lookup = FluidRecipeIntegration.representativeForKey(output, 1000).orElse(ItemStack.EMPTY);
        } else {
            var key = ResourceLocation.tryParse(item.isEmpty() ? output : item);
            if (key == null) return null;
            lookup = new ItemStack(BuiltInRegistries.ITEM.get(key));
        }
        if (lookup.isEmpty()) return null;
        return new RecipeTree.LookupJob(lookup, candidates -> {
            var ref = candidates.stream().filter(candidate -> recipe.equals(candidate.key())).findFirst()
                .orElseGet(() -> candidates.stream().filter(candidate -> !registry.isEmpty()
                    && registry.equals(candidate.registryId())
                    && (category.isEmpty() || category.equals(candidate.category().getRecipeType().getUid().toString())))
                    .findFirst().orElse(null));
            if (ref == null) return null;
            int count = data.has("count") ? Math.max(1, data.get("count").getAsInt()) : 1;
            var batches = data.has("batches") ? PlannerAmount.of(data.get("batches").getAsBigInteger()) : PlannerAmount.ONE;
            return RecipeTree.restore(
                ref,
                output,
                count,
                batches,
                true,
                flag(data, "manual", false),
                choices(data, "recipes"),
                choices(data, "inputs"),
                flag(data, "explicitOutput", false)
            ).orElse(null);
        });
    }

    public static BookmarkGroup finishRestore(JsonObject data, RecipeTree tree) {
        if (!string(data, "output").equals(tree.root().ingredientKey())) return null;
        var group = new BookmarkGroup(string(data, "id"), tree);
        group.rows = flag(data, "rows", true);
        group.collapsed = flag(data, "collapsed", false);
        group.linked = flag(data, "linked", true);
        if (data.has("collapsedRecipes") && data.get("collapsedRecipes").isJsonArray()) {
            for (var value : data.getAsJsonArray("collapsedRecipes")) {
                if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) group.collapsedRecipes.add(value.getAsString());
            }
        }
        return group;
    }

    private static Map<String, String> choices(JsonObject data, String name) {
        Map<String, String> result = new HashMap<>();
        if (data.has(name) && data.get(name).isJsonObject()) {
            data.getAsJsonObject(name).entrySet().forEach(entry -> {
                if (entry.getValue().isJsonPrimitive() && entry.getValue().getAsJsonPrimitive().isString()) {
                    result.put(entry.getKey(), entry.getValue().getAsString());
                }
            });
        }
        return result;
    }
}
