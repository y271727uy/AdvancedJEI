package com.y271727uy.advancedjei.mixin.jei.gui.overlay.bookmarks;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.y271727uy.advancedjei.feature.bookmark.BookmarkGroup;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeBookmarkInput;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.ui.FavoriteRecipes;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeChainPanel;
import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeIcons;
import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeScreen;

import mezz.jei.gui.overlay.ingredients.IngredientGridWithNavigation;
import com.y271727uy.advancedjei.integration.jei.JeiExtraInputArea;
import com.y271727uy.advancedjei.config.Config;
import mezz.jei.common.util.ImmutableRect2i;
import mezz.jei.gui.bookmarks.BookmarkList;
import mezz.jei.api.runtime.IRecipesGui;
import mezz.jei.common.input.UserInput;
import mezz.jei.gui.elements.IconButton;
import mezz.jei.gui.input.InputArea;
import mezz.jei.gui.overlay.bookmarks.BookmarkOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

import java.util.*;

@Mixin(value = BookmarkOverlay.class, remap = false)
public abstract class BookmarkOverlayMixin implements JeiExtraInputArea {
    @Shadow @Final private IngredientGridWithNavigation contents;
    @Unique private final RecipeChainPanel advancedjei$chain = new RecipeChainPanel();

    @ModifyArg(method = "updateBounds", index = 0, at = @At(value = "INVOKE",
        target = "Lmezz/jei/gui/overlay/ingredients/IngredientGridWithNavigation;updateBounds(Lmezz/jei/common/util/ImmutableRect2i;Ljava/util/Set;Lmezz/jei/common/util/ImmutablePoint2i;)V"))
    private ImmutableRect2i advancedjei$reserveGutter(ImmutableRect2i bounds) {
        return Config.RECIPE_TREE_ENABLED.get() && bounds.getWidth() >= 54
            ? bounds.cropLeft(Math.max(0, RecipeChainPanel.WIDTH - bounds.getX())) : bounds;
    }

    @Shadow public abstract boolean isListDisplayed();
    @Shadow @Final private BookmarkList bookmarkList;
    @Shadow @Final private IconButton historyButton;
    @Shadow @Final private IconButton bookmarkButton;
    @Unique private ImmutableRect2i jeiPlusPlus$area = ImmutableRect2i.EMPTY;

    @Unique private ImmutableRect2i advancedjei$favorite = ImmutableRect2i.EMPTY;
    @Unique private ImmutableRect2i advancedjei$lastHistoryBounds;

    @Unique private boolean jeiPlusPlus$visible() {
        Screen screen = Minecraft.getInstance().screen;
        return Config.RECIPE_TREE_ENABLED.get()
            && (screen instanceof AbstractContainerScreen<?> || screen instanceof IRecipesGui);
    }

    @Override
    public boolean jeiPlusPlus$containsExtraInput(double x, double y) {
        if (!jeiPlusPlus$visible()) return false;
        jeiPlusPlus$place();
        return advancedjei$favorite.contains(x, y) || jeiPlusPlus$area.contains(x, y) || (isListDisplayed() && advancedjei$chain.contains(x, y));
    }

    @Unique private void jeiPlusPlus$place() {
        RecipeTreeFavorites.bind(bookmarkList);
        ImmutableRect2i bounds = historyButton.getArea();
        if (bounds.equals(advancedjei$lastHistoryBounds)) {
            return;
        }
        advancedjei$lastHistoryBounds = bounds;
        if (!bounds.isEmpty()) {
            jeiPlusPlus$area = bounds.moveRight(bounds.getWidth() + 2);
            advancedjei$favorite = jeiPlusPlus$area.moveRight(bounds.getWidth() + 2);
        } else {
            advancedjei$favorite = jeiPlusPlus$area = ImmutableRect2i.EMPTY;
        }
    }

    @ModifyReturnValue(method = "isListDisplayed", at = @At("RETURN"), remap = false)
    private boolean jeiPlusPlus$list(boolean displayed) {
        return displayed && !(Minecraft.getInstance().screen instanceof RecipeTreeScreen);
    }

    @Inject(method = "drawForeground", at = @At("HEAD"), remap = false)
    private void advancedjei$chainBackground(Minecraft mc, GuiGraphics graphics, int x, int y, float partial, CallbackInfo ci) {
        boolean show = jeiPlusPlus$visible() && isListDisplayed() && !FavoriteRecipes.active();
        advancedjei$chain.draw(graphics, contents, show, x, y);
    }

    @Inject(method = "drawForeground", at = @At("TAIL"), remap = false)
    private void jeiPlusPlus$draw(Minecraft mc, GuiGraphics graphics, int x, int y, float partial, CallbackInfo ci) {
        jeiPlusPlus$render(graphics, x, y);
        advancedjei$chain.nativeDrag.preview(graphics, x, y);
    }

    @Unique private void jeiPlusPlus$render(GuiGraphics graphics, int x, int y) {
        if (!jeiPlusPlus$visible()) return;
        jeiPlusPlus$place();
        if (jeiPlusPlus$area.isEmpty()) return;
        RecipeTreeIcons.drawFavoriteButton(graphics, advancedjei$favorite, advancedjei$favorite.contains(x, y));
        RecipeTreeIcons.drawGlobalButton(graphics, jeiPlusPlus$area,
            jeiPlusPlus$area.contains(x, y),
            RecipeTreeSession.tree() != null);
    }

    @WrapMethod(method = "drawTooltips", remap = false)
    private void jeiPlusPlus$tooltip(Minecraft mc, GuiGraphics graphics, int x, int y, Operation<Void> original) {
        boolean visible = jeiPlusPlus$visible();
        if (visible) {
            jeiPlusPlus$place();
            if (advancedjei$chain.nativeDrag.dragging() || advancedjei$chain.contains(x, y)) {
                advancedjei$chain.tooltip(graphics, x, y);
                return;
            }
            if (advancedjei$favorite.contains(x, y)) {
                graphics.renderTooltip(mc.font, Component.translatable("advancedjei.favorite_recipes.title"), x, y);
                return;
            }
            if (jeiPlusPlus$area.contains(x, y)) {
                graphics.renderTooltip(mc.font, List.of(Component.translatable("advancedjei.recipe_tree.global_button"),
                    Component.translatable(RecipeTreeSession.tree() == null
                        ? "advancedjei.recipe_tree.empty_hint"
                        : advancedjei$chain.confirming(advancedjei$editedGroup(), true)
                            ? "advancedjei.chain.clear_confirm" : "advancedjei.recipe_tree.global_button.clear")), Optional.empty(), x, y);
            }
        }
        original.call(mc, graphics, x, y);
    }

    @ModifyReturnValue(method = "createInputArea", at = @At("RETURN"), remap = false)
    private InputArea jeiPlusPlus$areaInput(InputArea area) {
        var controls = new RecipeTreeBookmarkInput(
            area.controls(), advancedjei$chain, (x, y) -> jeiPlusPlus$area.contains(x, y)
                || advancedjei$favorite.contains(x, y)
                || (FavoriteRecipes.active() && bookmarkButton.getArea().contains(x, y)),
            this::jeiPlusPlus$visible, this::jeiPlusPlus$pressTreeButton
        );
        return new InputArea(
            area.name(), area.area(), area.blocksUnhandledMouseInput(), controls,
            area.commands(), advancedjei$chain.nativeDrag.sources(area.dragSources(),
                () -> jeiPlusPlus$visible() && isListDisplayed() && !FavoriteRecipes.active()), area.apiDragHandler(), area.keyboardNavigation()
        );
    }

    @Unique
    private BookmarkGroup advancedjei$editedGroup() {
        var tree = RecipeTreeSession.tree();
        for (var group : RecipeTreeSession.groups()) {
            if (group.tree == tree) return group;
        }
        return null;
    }

    @Unique
    private void jeiPlusPlus$pressTreeButton(UserInput input) {
        if (input.isSimulate()) return;
        Screen screen = Minecraft.getInstance().screen;
        if (FavoriteRecipes.active() && bookmarkButton.getArea().contains(input.getMouseX(), input.getMouseY())) {
            FavoriteRecipes.showPanel(false);
            return;
        }
        if (advancedjei$favorite.contains(input.getMouseX(), input.getMouseY())) {
            FavoriteRecipes.showPanel(!FavoriteRecipes.active());
            return;
        }
        if (input.getKey().getValue() == 1) {
            var group = advancedjei$editedGroup();
            if (group != null) advancedjei$chain.requestDelete(group, true);
            else RecipeTreeSession.clear();
            return;
        }
        if (screen instanceof RecipeTreeScreen treeScreen) treeScreen.onClose();
        else if (input.getKey().getValue() == 0) RecipeTreeScreen.openCurrent(screen);
    }
}
