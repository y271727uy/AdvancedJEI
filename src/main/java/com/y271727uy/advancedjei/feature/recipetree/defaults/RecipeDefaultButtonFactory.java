package com.y271727uy.advancedjei.feature.recipetree.defaults;

import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeRef;

import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeIcons;

import com.y271727uy.advancedjei.config.Config;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.buttons.IButtonState;
import mezz.jei.api.gui.buttons.IIconButtonController;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.recipe.advanced.IRecipeButtonControllerFactory;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

public final class RecipeDefaultButtonFactory implements IRecipeButtonControllerFactory {
    private final IDrawable blankIcon;

    public RecipeDefaultButtonFactory(IGuiHelper guiHelper) {
        this.blankIcon = guiHelper.createBlankDrawable(10, 10);
    }

    @Override
    @Nullable
    public <T> IIconButtonController createButtonController(IRecipeLayoutDrawable<T> layout) {
        if (!Config.RECIPE_TREE_ENABLED.get() || !RecipeLookup.isSupported(layout)) {
            return null;
        }
        return new Controller(RecipeLookup.recipeRef(layout), blankIcon);
    }

    private static final class Controller implements IIconButtonController {
        private final RecipeRef recipe;
        private final IDrawable icon;
        @Nullable
        private IButtonState state;
        private boolean statusResolved;

        private Controller(RecipeRef recipe, IDrawable icon) {
            this.recipe = recipe;
            this.icon = icon;
        }

        @Override
        public boolean onPress(mezz.jei.api.gui.inputs.IJeiUserInput input) {
            if (!Config.RECIPE_TREE_ENABLED.get()) {
                return false;
            }
            if (input.isSimulate()) {
                return true;
            }
            var snapshot = RecipeLookup.snapshot(recipe);
            if (snapshot == null || snapshot.outputs().isEmpty()) {
                return false;
            }
            RecipeTreeDefaults.toggle(snapshot);
            return true;
        }

        /**
         * JEI builds a layout (and this button) for every recipe in a category
         * when it sorts craftable recipes first, often thousands in one frame.
         * Resolving the default status here would build a recipe snapshot and an
         * output lookup for each of them, so it is deferred until the button is
         * shown: JEI only ticks and draws layouts on the visible page.
         */
        @Override
        public void initState(IButtonState state) {
            this.state = state;
            state.setIcon(icon);
            state.setActive(Config.RECIPE_TREE_ENABLED.get());
            state.setForcePressed(false);
        }

        @Override
        public void updateState(IButtonState state) {
            this.state = state;
            boolean enabled = Config.RECIPE_TREE_ENABLED.get();
            state.setActive(enabled);
            state.setForcePressed(enabled && RecipeTreeDefaults.getStatus(recipe) == RecipeTreeDefaults.Status.FULL);
            statusResolved = true;
        }

        @Override
        public void getTooltips(ITooltipBuilder tooltip) {
            if (!Config.RECIPE_TREE_ENABLED.get()) {
                return;
            }
            RecipeTreeDefaults.Status status = RecipeTreeDefaults.getStatus(recipe);
            String key = switch (status) {
                case FULL -> "advancedjei.recipe_tree.default.unset";
                case PARTIAL -> "advancedjei.recipe_tree.default.partial";
                case EMPTY -> "advancedjei.recipe_tree.default.set";
            };
            tooltip.add(Component.translatable(key));
        }

        @Override
        public void drawExtras(GuiGraphics graphics, Rect2i area, int mouseX, int mouseY, float partialTicks) {
            if (!statusResolved && state != null) {
                // Drawn before its first tick: resolve now so the pressed state
                // is right from the next frame instead of the next tick.
                updateState(state);
            }
            int x = area.getX() + Math.max(0, (area.getWidth() - 10 + 1) / 2);
            int y = area.getY() + Math.max(0, (area.getHeight() - 10 + 1) / 2);
            RecipeTreeIcons.drawDefault(graphics, x, y);
        }
    }
}
