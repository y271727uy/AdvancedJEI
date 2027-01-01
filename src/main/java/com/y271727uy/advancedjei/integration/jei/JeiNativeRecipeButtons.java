package com.y271727uy.advancedjei.integration.jei;

import com.y271727uy.advancedjei.feature.recipetree.defaults.RecipeDefaultButtonFactory;
import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeButtonFactory;


import com.y271727uy.advancedjei.feature.recipetree.ui.FavoriteRecipeButtonFactory;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.helpers.IGuiHelper;

public final class JeiNativeRecipeButtons {
    private JeiNativeRecipeButtons() {}

    public static void register(IAdvancedRegistration registration) {
        IGuiHelper helper = registration.getJeiHelpers().getGuiHelper();
        registration.addRecipeButtonFactory(new RecipeTreeButtonFactory(helper));
        registration.addRecipeButtonFactory(new FavoriteRecipeButtonFactory());
        registration.addRecipeButtonFactory(new RecipeDefaultButtonFactory(helper));
    }
}
