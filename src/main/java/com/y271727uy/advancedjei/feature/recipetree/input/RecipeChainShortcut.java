package com.y271727uy.advancedjei.feature.recipetree.input;

import com.y271727uy.advancedjei.input.AdvancedKeys;

import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;

import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import com.y271727uy.advancedjei.feature.recipetree.defaults.RecipeTreeDefaults;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;


import com.y271727uy.advancedjei.config.Config;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.gui.recipes.RecipesGui;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.Optional;

final class RecipeChainShortcut {
    private RecipeChainShortcut() {}

    static boolean handle(Screen screen, double x, double y) {
        if (!Config.RECIPE_TREE_ENABLED.get() || RecipeTreeSession.isResolving()
            || AdvancedKeys.typing(screen)) return false;

        var runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime == null) return false;
        if (screen instanceof RecipesGui recipes) {
            var hovered = recipes.getRecipeLayoutUnderMouse(x, y);
            if (hovered.isPresent()) {
                var layout = hovered.get().getRecipeLayout();
                var hit = layout.getSlotUnderMouse(x, y);
                if (hit.isEmpty() || hit.get().slot().getRole() != RecipeIngredientRole.OUTPUT) return false;
                var slot = hit.get().slot();
                return slot.getDisplayedIngredient().or(() -> slot.getAllIngredients().findFirst())
                    .flatMap(RecipeChainShortcut::stack)
                    .map(output -> RecipeTreeSession.startChain(layout, output)).orElse(false);
            }
        } else if (!(screen instanceof AbstractContainerScreen<?>)) return false;

        var hovered = runtime.getIngredientListOverlay().getIngredientUnderMouse()
            .or(() -> runtime.getBookmarkOverlay().getIngredientUnderMouse())
            .flatMap(RecipeChainShortcut::stack);
        if (hovered.isEmpty() && screen instanceof AbstractContainerScreen<?> container) {
            var slot = container.getSlotUnderMouse();
            if (slot != null && slot.hasItem()) hovered = Optional.of(slot.getItem());
        }
        return hovered.map(RecipeChainShortcut::fromItem).orElse(false);
    }

    private static Optional<ItemStack> stack(ITypedIngredient<?> ingredient) {
        return ingredient.getItemStack().or(() -> FluidRecipeIntegration.representativeContainer(ingredient));
    }

    private static boolean fromItem(ItemStack item) {
        var output = TreeStacks.copyStack(item);
        return RecipeTreeSession.startChain(new RecipeTree.LookupJob(output, candidates -> {
            var preferred = RecipeTreeFavorites.bookmarkedRecipe(output, candidates)
                .orElseGet(() -> RecipeTreeDefaults.getPreferredRecipe(output, candidates));
            if (preferred == null) {
                var crafting = candidates.stream()
                    .filter(ref -> RecipeTypes.CRAFTING.equals(ref.category().getRecipeType()))
                    .filter(RecipeTreeDefaults::allowsAutomaticRecipe).toList();
                if (crafting.size() == 1) preferred = crafting.get(0);
                else if (candidates.size() == 1 && RecipeTreeDefaults.allowsAutomaticRecipe(candidates.get(0))) {
                    preferred = candidates.get(0);
                }
            }
            return preferred == null ? null : RecipeLookup.createLayout(preferred)
                .flatMap(layout -> RecipeTree.open(layout, output, false)).orElse(null);
        }), Component.translatable("advancedjei.chain.choose_output", AdvancedKeys.CHAIN.getTranslatedKeyMessage()));
    }
}
