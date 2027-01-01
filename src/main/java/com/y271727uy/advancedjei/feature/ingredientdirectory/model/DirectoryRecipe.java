package com.y271727uy.advancedjei.feature.ingredientdirectory.model;


import mezz.jei.api.ingredients.ITypedIngredient;

import java.util.List;

public record DirectoryRecipe(List<ITypedIngredient<?>> ingredients) {
    public DirectoryRecipe {
        ingredients = List.copyOf(ingredients);
    }
}
