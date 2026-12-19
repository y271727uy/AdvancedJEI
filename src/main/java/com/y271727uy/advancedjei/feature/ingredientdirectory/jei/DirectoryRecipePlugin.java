package com.y271727uy.advancedjei.feature.ingredientdirectory.jei;

import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;

import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.defaults.RecipeTreeDefaults;
import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeIcons;


import com.y271727uy.advancedjei.integration.jei.JeiNativeRecipeButtons;

import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import com.y271727uy.advancedjei.AdvancedJEI;

@JeiPlugin
public final class DirectoryRecipePlugin implements IModPlugin {
    private static volatile DirectoryRecipeCategory category;
    private static volatile IJeiRuntime jeiRuntime;

    @Override
    public ResourceLocation getPluginUid() {
        return new ResourceLocation(AdvancedJEI.MODID, "jei_plugin");
    }

    @Override
    public void registerCategories(IRecipeCategoryRegistration registration) {
        IGuiHelper guiHelper = registration.getJeiHelpers().getGuiHelper();
        RecipeTreeIcons.initialize(guiHelper);
        category = new DirectoryRecipeCategory(guiHelper);
        registration.addRecipeCategories(category);
    }

    @Override
    public void registerRecipes(IRecipeRegistration registration) {
        // Directory recipes are supplied on demand through IRecipesGui.showRecipes.
    }

    @Override
    public void registerAdvanced(IAdvancedRegistration registration) {
        JeiNativeRecipeButtons.register(registration);
    }

    public static DirectoryRecipeCategory getCategory() {
        return category;
    }

    public static IJeiRuntime getJeiRuntime() {
        return jeiRuntime;
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime runtime) {
        RecipeTreeFavorites.clearRuntime();
        jeiRuntime = runtime;
        RecipeLookup.clearCaches();
        RecipeTreeDefaults.reload();
        // JEI 15.75 sets Internal.getJeiRuntime() after onRuntimeAvailable returns;
        // defer layout-creating restoration until the runtime is fully published.
        Minecraft.getInstance().execute(() -> {
            if (jeiRuntime != runtime) {
                return;
            }
            RecipeTreeSession.resumeAfterRuntimeReload();
            // JEI may already have populated its slots before the runtime callback cleared the projection.
            if (runtime.getBookmarkOverlay() instanceof mezz.jei.gui.overlay.bookmarks.BookmarkOverlay overlay) {
                overlay.getBookmarkList().getElements();
            }
        });
    }

    @Override
    public void onRuntimeUnavailable() {
        jeiRuntime = null;
        RecipeLookup.clearCaches();
        RecipeTreeSession.suspendForRuntimeReload();
        RecipeTreeFavorites.clearRuntime();
    }
}
