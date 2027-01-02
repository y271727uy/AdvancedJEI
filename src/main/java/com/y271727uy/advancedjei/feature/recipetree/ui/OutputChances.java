package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import com.y271727uy.advancedjei.feature.recipetree.integration.JeiTooltipIntegration;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.common.gui.JeiTooltip;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.regex.Pattern;

/** Display only. JEI exposes slot tooltips, not a standardized chance value. */
final class OutputChances {
    static final int ORANGE = 0xFFFF982E;
    // An explicit 100% is guaranteed. Keep fractional percentages and localized spacing.
    private static final Pattern PERCENT = Pattern.compile(
        "(?<![\\d.,])(?:\\d{1,2}(?:[.,]\\d+)?|[.,]\\d+)[\\s\\p{Zs}]*[%％٪]");

    record Hint(String key, Component line) {}
    private final IdentityHashMap<RecipeSnapshot, List<Hint>> cache = new IdentityHashMap<>();
    private RecipeSnapshot pending;

    List<Hint> get(RecipeSnapshot recipe) {
        var result = cache.get(recipe);
        if (result != null) return result;
        // Only visible nodes/rows request work. Don't build up a backlog while scrolling.
        if (pending == null) pending = recipe;
        return List.of();
    }

    boolean ready(RecipeSnapshot recipe) {
        return cache.containsKey(recipe);
    }

    void beginFrame(RecipeSnapshot hovered) {
        var recipe = hovered != null && !ready(hovered) ? hovered : pending;
        pending = null;
        if (recipe != null && DirectoryRecipePlugin.getJeiRuntime() != null) {
            cache.put(recipe, read(recipe));
        }
    }

    void clear() {
        pending = null;
        cache.clear();
    }

    private static List<Hint> read(RecipeSnapshot recipe) {
        var jei = DirectoryRecipePlugin.getJeiRuntime();
        if (jei == null) return List.of();
        List<Hint> lines = new ArrayList<>();
        try {
            RecipeLookup.createLayout(recipe.ref()).ifPresent(layout -> {
                for (var view : layout.getRecipeSlotsView().getSlotViews()) {
                    if (view.getRole() != RecipeIngredientRole.OUTPUT || !(view instanceof IRecipeSlotDrawable slot)) continue;
                    try {
                        slot.getDisplayedIngredient().ifPresent(ingredient ->
                            collect(slot, ingredient, jei.getIngredientManager(), lines));
                    } catch (RuntimeException | LinkageError ignored) {
                        // Third-party tooltip callbacks may require their own screen.
                    }
                }
            });
        } catch (RuntimeException | LinkageError ignored) {
            // The recipe tree can outlive a JEI layout.
        }
        return List.copyOf(lines);
    }

    // drawTooltip uses the same callbacks but cannot expose the lines for the border.
    @SuppressWarnings({"deprecation", "removal"})
    private static <T> void collect(IRecipeSlotDrawable slot, ITypedIngredient<T> ingredient,
                                    IIngredientManager manager, List<Hint> lines) {
        var tooltip = new JeiTooltip();
        try {
            slot.getTooltip(tooltip);
        } catch (RuntimeException | LinkageError ignored) {
            // A broken callback need not prevent reading the renderer itself.
        }
        int previous = lines.size();
        collectLines(tooltip, ingredient, manager, lines);
        if (lines.size() == previous) {
            var legacy = new JeiTooltip();
            JeiTooltipIntegration.addSlotRendererTooltip(legacy, slot, manager, ingredient);
            collectLines(legacy, ingredient, manager, lines);
        }
    }

    private static <T> void collectLines(JeiTooltip tooltip, ITypedIngredient<T> ingredient,
                                         IIngredientManager manager, List<Hint> lines) {
        var candidates = tooltip.getLegacyComponents().stream()
            .filter(line -> PERCENT.matcher(line.getString()).find()).toList();
        if (candidates.isEmpty()) return;

        // Ignore percentages already on the ingredient, e.g. equipment attributes.
        var ordinary = new JeiTooltip();
        JeiTooltipIntegration.addIngredientTooltip(ordinary, manager, ingredient);
        var original = ordinary.getLegacyComponents().stream().map(Component::getString).toList();
        for (var line : candidates) {
            if (!original.contains(line.getString())) add(ingredient, manager, line, lines);
        }
    }

    private static <T> void add(ITypedIngredient<T> ingredient, IIngredientManager manager,
                                Component line, List<Hint> lines) {
        var name = manager.getIngredientHelper(ingredient.getType()).getDisplayName(ingredient.getIngredient());
        var key = ingredient.getItemStack().or(() -> FluidRecipeIntegration.representativeContainer(ingredient))
            .map(IngredientKeys::ingredientKey).orElse("");
        var hint = new Hint(key, Component.empty().append(Component.literal(name + "  ").withStyle(ChatFormatting.GOLD))
            .append(line.copy()));
        if (!lines.contains(hint)) lines.add(hint);
    }
}
