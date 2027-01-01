package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.advancedjei.input.AdvancedKeys;

import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;

import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;


import com.y271727uy.advancedjei.config.Config;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.buttons.IButtonState;
import mezz.jei.api.gui.buttons.IIconButtonController;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.recipe.advanced.IRecipeButtonControllerFactory;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/** Adds an item-free tree glyph next to each real JEI recipe. */
public final class RecipeTreeButtonFactory implements IRecipeButtonControllerFactory {
    private final IDrawable blankIcon;

    public RecipeTreeButtonFactory(IGuiHelper guiHelper) {
        this.blankIcon = guiHelper.createBlankDrawable(10, 10);
    }

    @Override
    @Nullable
    public <T> IIconButtonController createButtonController(IRecipeLayoutDrawable<T> layout) {
        if (!RecipeLookup.isSupported(layout)) {
            return null;
        }
        return new Controller<>(layout, blankIcon);
    }

    private static final class Controller<T> implements IIconButtonController {
        private final IRecipeLayoutDrawable<T> layout;
        private final IDrawable icon;
        @Nullable
        private IButtonState state;
        private boolean stateResolved;

        private Controller(IRecipeLayoutDrawable<T> layout, IDrawable icon) {
            this.layout = layout;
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
            if (!RecipeTreeSession.isResolving()) {
                if (Screen.hasShiftDown()) {
                    RecipeTreeSession.startChain(layout, null);
                    return true;
                }
                if (Screen.hasAltDown()) {
                    RecipeTreeSession.startManualChain(layout, null);
                    return true;
                }
                if (Screen.hasControlDown()) {
                    var group = RecipeTreeSession.selectedGroup();
                    RecipeTreeSession.addRecipeToGroup(group, layout, added -> {
                        var player = net.minecraft.client.Minecraft.getInstance().player;
                        if (player != null) player.displayClientMessage(Component.translatable(
                            group == null ? "advancedjei.chain.no_group" : added
                                ? "advancedjei.chain.added" : "advancedjei.chain.unmatched"), true);
                    });
                    return true;
                }
            }
            RecipeTreeScreen.openFromRecipeButton(layout);
            return true;
        }

        /**
         * While a tree node is picking a recipe, isCurrentResolution builds a
         * recipe snapshot. JEI may create this button for every recipe in the
         * category at once, so the check waits until the button is ticked or
         * drawn, which JEI only does for the visible page.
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
            state.setActive(Config.RECIPE_TREE_ENABLED.get());
            state.setForcePressed(RecipeTreeSession.isCurrentResolution(layout));
            stateResolved = true;
        }

        @Override
        public void getTooltips(ITooltipBuilder tooltip) {
            String key = RecipeTreeSession.isCurrentResolution(layout)
                ? "advancedjei.recipe_tree.clear_resolution_button"
                : (RecipeTreeSession.canResolve(layout)
                    ? "advancedjei.recipe_tree.resolve_button"
                    : "advancedjei.recipe_tree.button");
            tooltip.add(Component.translatable(key));
            if (!RecipeTreeSession.isResolving()) {
                tooltip.add(Component.translatable("advancedjei.chain.shortcut", AdvancedKeys.CHAIN.getTranslatedKeyMessage()));
                tooltip.add(Component.translatable("advancedjei.chain.create"));
                tooltip.add(Component.translatable("advancedjei.chain.manual"));
                var group = RecipeTreeSession.selectedGroup();
                if (group != null) tooltip.add(Component.translatable("advancedjei.chain.append",
                    RecipeTreeSession.groups().indexOf(group) + 1, group.tree.root().stack().getHoverName()));
            }
        }

        @Override
        public void drawExtras(GuiGraphics graphics, Rect2i area, int mouseX, int mouseY, float partialTicks) {
            if (!stateResolved && state != null) {
                updateState(state);
            }
            int x = area.getX() + Math.max(0, (area.getWidth() - 10 + 1) / 2);
            int y = area.getY() + Math.max(0, (area.getHeight() - 10 + 1) / 2);
            RecipeTreeIcons.drawTree(graphics, x, y);
        }
    }
}
