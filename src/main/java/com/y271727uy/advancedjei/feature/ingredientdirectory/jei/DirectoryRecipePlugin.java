package com.y271727uy.advancedjei.feature.ingredientdirectory.jei;

import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;

import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.defaults.RecipeTreeDefaults;
import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeIcons;


import com.y271727uy.advancedjei.integration.jei.JeiNativeRecipeButtons;

import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import com.y271727uy.advancedjei.AdvancedJEI;

@JeiPlugin
public final class DirectoryRecipePlugin implements IModPlugin {
    private static final ResourceLocation UID = new ResourceLocation(AdvancedJEI.MODID, "jei_plugin");
    private static volatile DirectoryRecipeCategory directory;
    private static volatile IJeiRuntime active;

    public static DirectoryRecipeCategory getCategory() { return directory; }
    public static IJeiRuntime getJeiRuntime() { return active; }

    @Override public ResourceLocation getPluginUid() { return UID; }

    @Override
    public void registerCategories(IRecipeCategoryRegistration event) {
        var gui = event.getJeiHelpers().getGuiHelper();
        RecipeTreeIcons.initialize(gui);
        directory = new DirectoryRecipeCategory(gui);
        event.addRecipeCategories(directory);
    }

    @Override
    public void registerAdvanced(IAdvancedRegistration event) {
        JeiNativeRecipeButtons.register(event);
    }

    private static void publish(IJeiRuntime next) {
        active = next;
        RecipeLookup.clearCaches();
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime next) {
        RecipeTreeFavorites.clearRuntime();
        publish(next);
        RecipeTreeDefaults.reload();
        Minecraft.getInstance().execute(() -> restore(next));
    }

    private static void restore(IJeiRuntime expected) {
        if (active != expected) return;
        RecipeTreeSession.resumeAfterRuntimeReload();
        var bookmarks = expected.getBookmarkOverlay();
        if (bookmarks instanceof mezz.jei.gui.overlay.bookmarks.BookmarkOverlay view) {
            view.getBookmarkList().getElements();
        }
    }

    @Override
    public void onRuntimeUnavailable() {
        publish(null);
        RecipeTreeSession.suspendForRuntimeReload();
        RecipeTreeFavorites.clearRuntime();
    }
}
