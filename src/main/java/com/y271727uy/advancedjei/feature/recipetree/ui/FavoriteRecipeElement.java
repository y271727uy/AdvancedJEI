package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeRef;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.IIngredientRenderer;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IRecipesGui;
import mezz.jei.common.gui.JeiTooltip;
import mezz.jei.common.input.IInternalKeyMappings;
import mezz.jei.common.input.UserInput;
import mezz.jei.common.input.interaction.InputAction;
import mezz.jei.gui.bookmarks.IBookmark;
import mezz.jei.gui.overlay.bookmarks.BookmarkOverlay;
import mezz.jei.gui.overlay.elements.IElement;
import mezz.jei.gui.overlay.ingredients.IngredientGridTooltipHelper;
import mezz.jei.gui.util.FocusUtil;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.Optional;

final class FavoriteRecipeElement<T> implements IElement<T> {
    private final String key;
    private final ItemStack output;
    private final ITypedIngredient<T> typed;
    private Optional<RecipeRef> resolved;

    FavoriteRecipeElement(String key, ItemStack output, ITypedIngredient<T> typed) {
        this.key = key;
        this.output = output;
        this.typed = typed;
    }

    // Resolve only the visible page. Different recipes can share an output.
    private Optional<RecipeRef> recipe() {
        if (resolved == null) {
            var choices = RecipeLookup.preview(output, null);
            if (choices == null) return Optional.empty();
            resolved = choices.stream().filter(ref -> ref.key().equals(key)).findFirst();
        }
        return resolved;
    }

    @Override public ITypedIngredient<T> getTypedIngredient() { return typed; }
    @Override public Optional<IBookmark> getBookmark() { return Optional.empty(); }
    @Override public boolean isVisible() { return true; }
    @Override public void tick() {}

    @Override
    public IDrawable createRenderOverlay() {
        var icon = recipe().map(ref -> RecipeTreeFavorites.categoryIcon(ref.category())).orElse(RecipeTreeIcons.favorite);
        return new RecipeTreeFavorites.AmountOverlay("", 0xFFFFFFFF, icon);
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void show(IRecipesGui gui, FocusUtil focus, List<RecipeIngredientRole> roles) {
        var client = net.minecraft.client.Minecraft.getInstance();
        var origin = client.screen;
        if (RecipeLookup.preview(output, () -> {
            if (client.screen == origin && FavoriteRecipes.elements().contains(this)) show(gui, focus, roles);
        }) == null) return;
        recipe().ifPresent(ref -> gui.showRecipes((IRecipeCategory) ref.category(),
            List.of(ref.recipe()), List.<IFocus<?>>of()));
    }

    @Override
    public Optional<InputAction> prepareAction(UserInput input, IInternalKeyMappings keys) {
        if (!input.isMouseInput() || input.getKey().getValue() != 1) return Optional.empty();
        return Optional.of(new InputAction(release -> {
            if (!release.isSimulate()) FavoriteRecipes.toggle(key, output);
        }).when(() -> FavoriteRecipes.active() && FavoriteRecipes.elements().contains(this))
            .within((x, y) -> {
                var runtime = DirectoryRecipePlugin.getJeiRuntime();
                return runtime != null && runtime.getBookmarkOverlay() instanceof BookmarkOverlay overlay
                    && overlay.isListDisplayed() && overlay.getIngredientUnderMouse(x, y)
                        .anyMatch(click -> click.getElement() == this);
            }));
    }

    @Override
    public void getTooltip(JeiTooltip tooltip, IngredientGridTooltipHelper grid,
                           IIngredientRenderer<T> renderer, IIngredientHelper<T> helper) {
        grid.getIngredientTooltip(tooltip, typed, renderer, helper);
        tooltip.add(recipe().map(ref -> ref.category().getTitle())
            .orElse(Component.translatable("advancedjei.favorite_recipes.unavailable").withStyle(ChatFormatting.RED)));
        tooltip.add(Component.literal(key.substring(key.indexOf('|') + 1)).withStyle(ChatFormatting.DARK_GRAY));
        tooltip.add(Component.translatable("advancedjei.favorite_recipes.open").withStyle(ChatFormatting.GRAY));
    }
}
