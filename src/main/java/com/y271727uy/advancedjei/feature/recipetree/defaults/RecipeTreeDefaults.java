package com.y271727uy.advancedjei.feature.recipetree.defaults;

import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeRef;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.core.storage.AsyncFileWriter;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.CandidateSupply;
import com.y271727uy.advancedjei.AdvancedJEI;
import com.y271727uy.advancedjei.config.Config;
import net.minecraft.world.item.ItemStack;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

public final class RecipeTreeDefaults {
    public enum Status { EMPTY, PARTIAL, FULL }

    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static volatile RecipeTreeDefaults current;

    // The field names are part of the on-disk format.
    private record Choices(Map<String, String> resolutions, Set<String> disabled) {
        Choices() {
            this(new TreeMap<>(), new TreeSet<>());
        }

        Choices copy() {
            return new Choices(new TreeMap<>(resolutions), new TreeSet<>(disabled));
        }
    }

    private final Choices choices;
    private final Set<String> builtins;
    private final Set<String> selected;
    private final Map<String, Status> statuses = new ConcurrentHashMap<>();

    private RecipeTreeDefaults(Choices choices, Set<String> builtins) {
        this.choices = choices;
        this.builtins = builtins;
        selected = Set.copyOf(choices.resolutions.values());
    }

    private static RecipeTreeDefaults active() {
        var state = current;
        if (state != null) return state;
        synchronized (RecipeTreeDefaults.class) {
            if (current == null) reload();
            return current;
        }
    }

    private static final Set<String> pendingToggles = new HashSet<>();

    public static synchronized void reload() {
        pendingToggles.clear();
        AsyncFileWriter.flush();
        current = new RecipeTreeDefaults(readChoices(), readBuiltins());
        CandidateSupply.invalidateRecipes();
    }

    public static RecipeRef getPreferredRecipe(ItemStack output, List<RecipeRef> candidates) {
        return active().choose(IngredientKeys.ingredientKey(output), candidates);
    }

    private RecipeRef choose(String output, List<RecipeRef> options) {
        String pinned = choices.resolutions.get(output);
        RecipeRef fallback = null;
        for (var option : options) {
            if (choices.disabled.contains(option.key())) continue;
            if (option.key().equals(pinned)) return option;
            if (fallback == null && builtins.contains(option.registryId())) {
                if (pinned == null) return option;
                fallback = option;
            }
        }
        return fallback;
    }

    public static Status getStatus(RecipeRef ref) {
        var state = active();
        String key = ref.key();
        if (state.choices.disabled.contains(key)) return Status.EMPTY;
        if (!state.selected.contains(key) && !state.builtins.contains(ref.registryId())) return Status.EMPTY;
        var known = state.statuses.get(key);
        return known == null ? state.evaluate(RecipeLookup.snapshot(ref)) : known;
    }

    public static Status getStatus(RecipeSnapshot recipe) {
        return recipe == null ? Status.EMPTY : active().evaluate(recipe);
    }

    private Status evaluate(RecipeSnapshot snapshot) {
        if (snapshot == null || snapshot.outputs().isEmpty()) return Status.EMPTY;
        String id = snapshot.ref().key();
        var known = statuses.get(id);
        if (known != null) return known;

        Set<String> checked = new HashSet<>();
        boolean won = false;
        boolean lost = false;
        for (var product : snapshot.outputs()) {
            String key = IngredientKeys.ingredientKey(product);
            if (!checked.add(key)) continue;
            var candidates = RecipeLookup.preview(product, null);
            if (candidates == null) return Status.EMPTY;
            var winner = choose(key, candidates);
            if (winner != null && id.equals(winner.key())) won = true;
            else lost = true;
            if (won && lost) break;
        }
        Status result = !won ? Status.EMPTY : lost ? Status.PARTIAL : Status.FULL;
        statuses.put(id, result);
        return result;
    }

    public static synchronized void toggle(RecipeSnapshot recipe) {
        if (recipe == null || recipe.outputs().isEmpty()) return;
        String id = recipe.ref().key();
        if (pendingToggles.contains(id)) return;
        // The toggle must decide against a full candidate list, never the temporary display state.
        for (var output : recipe.outputs()) {
            long generation = CandidateSupply.recipeGeneration();
            if (RecipeLookup.preview(output, () -> resumeToggle(recipe, generation)) == null) {
                pendingToggles.add(id);
                return;
            }
        }
        var before = active();
        var next = before.choices.copy();
        boolean clear = before.evaluate(recipe) == Status.FULL;
        recipe.outputs().forEach(product -> {
            String key = IngredientKeys.ingredientKey(product);
            if (clear) next.resolutions.remove(key, id);
            else next.resolutions.put(key, id);
        });
        if (!clear) next.disabled.remove(id);
        else if (before.builtins.contains(recipe.ref().registryId())) next.disabled.add(id);

        current = new RecipeTreeDefaults(next, before.builtins);
        CandidateSupply.invalidateRecipes();
        try {
            AsyncFileWriter.writeUtf8(location(), JSON.toJson(next));
        } catch (RuntimeException ex) {
            System.getLogger(AdvancedJEI.MODID).log(System.Logger.Level.WARNING, "Cannot save recipe defaults", ex);
        }
        RecipeTreeSession.refreshDefaults();
    }

    private static synchronized void resumeToggle(RecipeSnapshot recipe, long generation) {
        if (!pendingToggles.remove(recipe.ref().key())) return;
        if (generation != CandidateSupply.recipeGeneration()) return;
        toggle(recipe);
    }

    public static boolean allowsAutomaticRecipe(RecipeRef recipe) {
        return !isExcludedFromAutomaticSelection(recipe.registryId())
            && !active().choices.disabled.contains(recipe.key());
    }

    public static boolean isExcludedFromAutomaticSelection(String recipeId) {
        return recipeId != null && (recipeId.endsWith("_ingot_from_nugget")
            || recipeId.endsWith("_ingot_from_nuggets"));
    }

    private static Path location() {
        return Config.directory().resolve(Config.RECIPE_DEFAULTS);
    }

    private static Set<String> strings(JsonElement node) {
        var values = new TreeSet<String>();
        if (node != null && node.isJsonArray()) {
            node.getAsJsonArray().forEach(value -> {
                if (value.isJsonPrimitive()) values.add(value.getAsString());
            });
        }
        return values;
    }

    private static Set<String> readBuiltins() {
        String path = "/assets/%s/recipe/defaults/emi.json".formatted(AdvancedJEI.MODID);
        try (var stream = RecipeTreeDefaults.class.getResourceAsStream(path)) {
            if (stream == null) return Set.of();
            var root = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            var ids = strings(root.getAsJsonObject().get("added"));
            ids.removeIf(id -> id.isEmpty() || isExcludedFromAutomaticSelection(id));
            return Set.copyOf(ids);
        } catch (IOException | RuntimeException ex) {
            System.getLogger(AdvancedJEI.MODID).log(System.Logger.Level.WARNING, path, ex);
            return Set.of();
        }
    }

    private static Choices readChoices() {
        var result = new Choices();
        Path source = location();
        if (Files.isRegularFile(source)) {
            try (var input = Files.newBufferedReader(source)) {
                JsonObject data = JsonParser.parseReader(input).getAsJsonObject();
                var pins = data.get("resolutions");
                if (pins != null && pins.isJsonObject()) {
                    pins.getAsJsonObject().entrySet().forEach(pair -> {
                        var value = pair.getValue();
                        if (value.isJsonPrimitive()) result.resolutions.put(pair.getKey(), value.getAsString());
                    });
                }
                result.disabled.addAll(strings(data.get("disabled")));
            } catch (IOException | RuntimeException ex) {
                System.getLogger(AdvancedJEI.MODID).log(System.Logger.Level.WARNING, source.toString(), ex);
            }
        }
        return result;
    }
}
