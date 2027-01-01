package com.y271727uy.advancedjei.feature.bookmark.navigation;


import mezz.jei.api.recipe.category.IRecipeCategory;

import java.util.Optional;

public final class RecipeBookmarkNavigationContext {
    private static final ThreadLocal<Optional<IRecipeCategory<?>>> active = new ThreadLocal<>();

    private RecipeBookmarkNavigationContext() {}

    public static Optional<IRecipeCategory<?>> category() {
        var scoped = active.get();
        return scoped == null ? Optional.empty() : scoped;
    }

    public static void showInCategoryFirst(IRecipeCategory<?> target, Runnable open) {
        var outer = active.get();
        active.set(Optional.ofNullable(target));
        try {
            open.run();
        } finally {
            if (outer != null) active.set(outer);
            else active.remove();
        }
    }
}
