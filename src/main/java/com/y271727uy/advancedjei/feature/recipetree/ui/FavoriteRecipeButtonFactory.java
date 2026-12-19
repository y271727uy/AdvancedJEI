package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.advancedjei.config.Config;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.buttons.IButtonState;
import mezz.jei.api.gui.buttons.IIconButtonController;
import mezz.jei.api.gui.inputs.IJeiUserInput;
import mezz.jei.api.recipe.advanced.IRecipeButtonControllerFactory;
import net.minecraft.network.chat.Component;

public final class FavoriteRecipeButtonFactory implements IRecipeButtonControllerFactory {
    @Override
    public <T> IIconButtonController createButtonController(IRecipeLayoutDrawable<T> layout) {
        if (!Config.RECIPE_TREE_ENABLED.get() || !RecipeLookup.isSupported(layout)) return null;
        var ref = RecipeLookup.recipeRef(layout);
        // Runtime identity hashes cannot be restored after a game restart.
        if (ref.registryId().isEmpty()) return null;
        String key = ref.key();
        return new IIconButtonController() {
            @Override
            public boolean onPress(IJeiUserInput input) {
                int button = input.getKey().getValue();
                if (button != 0 && button != 1) return false;
                if (input.isSimulate()) return true;
                if (button == 1) FavoriteRecipes.showPanel(true);
                else RecipeLookup.firstOutput(layout).ifPresent(stack -> FavoriteRecipes.toggle(key, stack));
                return true;
            }

            @Override
            public void initState(IButtonState state) {
                state.setIcon(RecipeTreeIcons.favorite);
                state.setActive(true);
                updateState(state);
            }

            @Override
            public void updateState(IButtonState state) {
                state.setForcePressed(FavoriteRecipes.contains(key));
            }

            @Override
            public void getTooltips(ITooltipBuilder tooltip) {
                tooltip.add(Component.translatable(FavoriteRecipes.contains(key)
                    ? "advancedjei.favorite_recipes.remove" : "advancedjei.favorite_recipes.add"));
            }
        };
    }
}
