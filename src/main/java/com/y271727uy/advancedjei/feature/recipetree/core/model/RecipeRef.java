package com.y271727uy.advancedjei.feature.recipetree.core.model;

import mezz.jei.api.recipe.category.IRecipeCategory;

public record RecipeRef(
    IRecipeCategory<?> category,
    Object recipe,
    String key,
    String registryId
) {
}
