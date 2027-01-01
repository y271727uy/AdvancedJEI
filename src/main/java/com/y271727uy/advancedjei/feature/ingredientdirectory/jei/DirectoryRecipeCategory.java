package com.y271727uy.advancedjei.feature.ingredientdirectory.jei;

import com.y271727uy.advancedjei.feature.ingredientdirectory.model.DirectoryRecipe;


import com.y271727uy.advancedjei.AdvancedJEI;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;

public final class DirectoryRecipeCategory implements IRecipeCategory<DirectoryRecipe> {
    public static final RecipeType<DirectoryRecipe> TYPE =
        RecipeType.create(AdvancedJEI.MODID, "ingredient_directory", DirectoryRecipe.class);

    private static final int SIDE = 9;
    private static final int PITCH = 18;
    private static final int INSET = 3;
    public static final int PAGE_SIZE = SIDE * SIDE;

    private final IDrawable canvas;
    private final IDrawable book;

    public DirectoryRecipeCategory(IGuiHelper gui) {
        canvas = gui.createBlankDrawable(SIDE * PITCH + 2 * INSET, SIDE * PITCH + 2 * INSET + 2);
        book = gui.createDrawableItemStack(Items.BOOK.getDefaultInstance());
    }

    @Override public RecipeType<DirectoryRecipe> getRecipeType() { return TYPE; }
    @Override public int getWidth() { return canvas.getWidth(); }
    @Override public int getHeight() { return canvas.getHeight(); }
    @Override public IDrawable getBackground() { return canvas; }
    @Override public IDrawable getIcon() { return book; }

    @Override
    public Component getTitle() {
        return Component.translatable(AdvancedJEI.MODID + ".category.ingredient_directory");
    }

    @Override
    public void setRecipe(IRecipeLayoutBuilder layout, DirectoryRecipe page, IFocusGroup focus) {
        var entries = page.ingredients().iterator();
        for (int row = 0; row < SIDE; row++) {
            for (int col = 0; col < SIDE; col++) {
                if (!entries.hasNext()) return;
                var slot = layout.addSlot(RecipeIngredientRole.INPUT, INSET + col * PITCH, INSET + row * PITCH);
                slot.addTypedIngredient(entries.next()).setStandardSlotBackground();
            }
        }
    }
}
