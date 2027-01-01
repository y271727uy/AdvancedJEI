package com.y271727uy.advancedjei.feature.bookmark;

import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;


import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** A persisted recipe chain, independent of the currently displayed tree. */
public final class BookmarkGroup {
    public final String id;
    public final RecipeTree tree;
    public boolean rows = true;
    public boolean collapsed;
    public boolean linked = true;
    public final Set<String> collapsedRecipes = new LinkedHashSet<>();

    public BookmarkGroup(RecipeTree tree) {
        this(UUID.randomUUID().toString(), tree);
    }

    public BookmarkGroup(String id, RecipeTree tree) {
        this.id = Objects.requireNonNull(id);
        this.tree = Objects.requireNonNull(tree);
    }
}
