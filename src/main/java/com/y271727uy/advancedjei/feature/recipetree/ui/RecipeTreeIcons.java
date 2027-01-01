package com.y271727uy.advancedjei.feature.recipetree.ui;


import com.y271727uy.advancedjei.AdvancedJEI;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.common.Internal;
import mezz.jei.common.util.ImmutableRect2i;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/** Shared bitmap icons for the global tree, recipe-tree and default-recipe buttons. */
public final class RecipeTreeIcons {
    private static IDrawable globalTree;
    static IDrawable favorite;
    private static IDrawable favoriteEnabled;
    private static IDrawable favoriteDisabled;
    private static IDrawable recipeTree;
    private static IDrawable defaultRecipe;
    // Separate branches, neighbours sharing an input, branches of different depth sharing one.
    private static final IDrawable[] views = new IDrawable[3];
    // Create chain, chain created, stats.
    private static final IDrawable[] actions = new IDrawable[3];

    private RecipeTreeIcons() {
    }

    static void drawCategoryFallback(GuiGraphics graphics, int x, int y, int color) {
        for (int cell = 0; cell < 9; cell++) {
            int left = x + 5 * (cell % 3);
            int top = y + 5 * (cell / 3);
            graphics.fill(left, top, left + 3, top + 3, color);
        }
    }

    private static IDrawable square(IGuiHelper gui, String asset, int size) {
        return gui.drawableBuilder(texture(asset + ".png"), 0, 0, size, size).setTextureSize(size, size).build();
    }

    public static void initialize(IGuiHelper gui) {
        favoriteEnabled = square(gui, "favorite_button_enabled", 16);
        favoriteDisabled = square(gui, "favorite_button_disabled", 16);
        favorite = square(gui, "recipe_favorite", 9);
        globalTree = square(gui, "recipe_tree_global", 18);
        recipeTree = square(gui, "recipe_tree", 10);
        defaultRecipe = square(gui, "recipe_default", 10);
        loadStrip(gui, "recipe_tree_views.png", views);
        loadStrip(gui, "recipe_tree_actions.png", actions);
    }

    private static void loadStrip(IGuiHelper guiHelper, String name, IDrawable[] icons) {
        for (int i = 0; i < icons.length; i++) {
            icons[i] = guiHelper.drawableBuilder(texture(name), i * 18, 0, 18, 18)
                .setTextureSize(icons.length * 18, 18).build();
        }
    }

    private static void drawButton(GuiGraphics g, int x, int y, boolean hovered, boolean pressed, IDrawable icon) {
        RenderSystem.setShaderColor(1, 1, 1, 1);
        Internal.getTextures().getButtonForState(pressed, true, hovered).draw(g, x, y, 20, 20);
        if (icon != null) icon.draw(g, x + 1, y + 1);
    }

    /** Use the installed JEI skin for normal, hovered and saved-tree selected states. */
    public static void drawGlobalButton(GuiGraphics graphics, ImmutableRect2i area, boolean hovered, boolean selected) {
        if (area.isEmpty()) return;
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        Internal.getTextures().getButtonForState(selected, true, hovered)
            .draw(graphics, area.getX(), area.getY(), area.getWidth(), area.getHeight());
        drawGlobalTree(graphics, area.getX() + (area.getWidth() - 18) / 2,
            area.getY() + (area.getHeight() - 18) / 2);
    }

    static void drawChainButton(GuiGraphics g, int x, int y, boolean hovered, boolean active) {
        drawButton(g, x, y, hovered, active, actions[active ? 1 : 0]);
    }

    static void drawStatsButton(GuiGraphics g, int x, int y, boolean hovered, boolean open) {
        drawButton(g, x, y, hovered, open, actions[2]);
    }

    static void drawViewButton(GuiGraphics g, int x, int y, boolean hovered, int view) {
        drawButton(g, x, y, hovered, false, views[view]);
    }

    static void drawCancelButton(GuiGraphics g, int x, int y, boolean hovered) {
        RenderSystem.setShaderColor(1, 1, 1, 1);
        Internal.getTextures().getButtonForState(false, true, hovered).draw(g, x, y, 20, 20);
        for (int d = 0; d < 10; d++) {
            g.fill(x + 5 + d, y + 5 + d, x + 7 + d, y + 7 + d, 0xFFFF6868);
            g.fill(x + 14 - d, y + 5 + d, x + 16 - d, y + 7 + d, 0xFFFF6868);
        }
    }

    public static void drawFavoriteButton(GuiGraphics graphics, ImmutableRect2i area, boolean hovered) {
        boolean active = FavoriteRecipes.active();
        Internal.getTextures().getButtonForState(active, true, hovered)
            .draw(graphics, area.getX(), area.getY(), area.getWidth(), area.getHeight());
        IDrawable icon = active ? favoriteEnabled : favoriteDisabled;
        icon.draw(graphics, area.getX() + (area.getWidth() - 16) / 2, area.getY() + (area.getHeight() - 16) / 2);
    }

    private static void paint(IDrawable icon, GuiGraphics gui, int x, int y) {
        if (icon != null) icon.draw(gui, x, y);
    }

    public static void drawGlobalTree(GuiGraphics gui, int x, int y) {
        paint(globalTree, gui, x, y);
    }

    public static void drawTree(GuiGraphics gui, int x, int y) {
        paint(recipeTree, gui, x, y);
    }

    public static void drawDefault(GuiGraphics gui, int x, int y) {
        paint(defaultRecipe, gui, x, y);
    }

    private static ResourceLocation texture(String name) {
        return new ResourceLocation(AdvancedJEI.MODID, "textures/gui/" + name);
    }
}
