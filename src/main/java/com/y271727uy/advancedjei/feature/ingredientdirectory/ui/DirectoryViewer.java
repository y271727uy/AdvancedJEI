package com.y271727uy.advancedjei.feature.ingredientdirectory.ui;

import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipeCategory;
import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.ingredientdirectory.model.DirectoryRecipe;


import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.runtime.IRecipesGui;

import java.util.List;

public final class DirectoryViewer {
    private DirectoryViewer() {}

    public static void show(IRecipesGui gui, List<ITypedIngredient<?>> entries) {
        var directory = DirectoryRecipePlugin.getCategory();
        if (entries.isEmpty() || directory == null) return;

        int size = DirectoryRecipeCategory.PAGE_SIZE;
        int lastPage = (entries.size() - 1) / size;
        var pages = java.util.stream.IntStream.rangeClosed(0, lastPage).mapToObj(index -> {
            int start = index * size;
            int length = Math.min(size, entries.size() - start);
            return new DirectoryRecipe(entries.subList(start, start + length));
        }).toList();
        gui.showRecipes(directory, pages, List.of());
    }
}
