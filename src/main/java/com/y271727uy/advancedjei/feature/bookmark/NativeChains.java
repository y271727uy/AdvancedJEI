package com.y271727uy.advancedjei.feature.bookmark;

import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;

import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.gui.bookmarks.RecipeBookmark;
import mezz.jei.gui.overlay.elements.IElement;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Links a collection of native recipe bookmarks to a single, independently editable manual tree. */
final class NativeChains {
    private NativeChains() {}

    static void message(String key) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.translatable("advancedjei.native." + key), true);
    }

    static IRecipeLayoutDrawable<?> recipe(IElement<?> element) {
        if (element == null || !(element.getBookmark().orElse(null) instanceof RecipeBookmark<?, ?> bookmark)) return null;
        try {
            return layoutFor(bookmark);
        } catch (RuntimeException ignored) {
            // A missing category or an incompatible recipe plugin must not invalidate the native group.
            return null;
        }
    }

    private static <R> IRecipeLayoutDrawable<?> layoutFor(RecipeBookmark<R, ?> recipe) {
        var runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime == null || !RecipeLookup.isSupportedCategory(recipe.getRecipeCategory())) return null;
        var focus = runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup();
        return runtime.getRecipeManager().createRecipeLayoutDrawable(recipe.getRecipeCategory(), recipe.getRecipe(), focus)
            .filter(RecipeLookup::isSupported).orElse(null);
    }

    static BookmarkGroup find(NativeLayout model, String group) {
        String id = model.chain(group);
        if (id.isEmpty()) return null;
        for (BookmarkGroup candidate : RecipeTreeSession.groups()) {
            if (candidate.id.equals(id)) return candidate;
        }
        return null;
    }

    record Link(BookmarkGroup chain, String target, Set<String> recipes) {}

    private static Set<String> recipes(NativeLayout model, String group) {
        return model.members(group).stream().filter(k -> k.startsWith("recipe|")).collect(java.util.stream.Collectors.toSet());
    }

    static Map<String, Link> snapshot(NativeLayout model) {
        Map<String, Link> links = new LinkedHashMap<>();
        for (String group : model.groups()) {
            var chain = find(model, group);
            if (chain != null) links.put(group, new Link(chain, model.target(group), recipes(model, group)));
        }
        return links;
    }

    static void reconcile(NativeLayout model, Map<String, Link> previous, Map<String, IElement<?>> elements) {
        previous.forEach((group, link) -> {
            if (!model.groups().contains(group)) {
                RecipeTreeSession.removeGroup(link.chain());
            } else if (!model.target(group).equals(link.target()) || !recipes(model, group).equals(link.recipes())) {
                rebuild(model, group, link.chain(), elements);
            }
        });
    }

    static void toggle(NativeLayout model, String group, Map<String, IElement<?>> elements) {
        var existing = find(model, group);
        if (existing == null) rebuild(model, group, null, elements);
        else {
            model.chain(group, "");
            RecipeTreeSession.removeGroup(existing);
        }
    }

    private static void rebuild(NativeLayout model, String group, BookmarkGroup existing, Map<String, IElement<?>> elements) {
        var layouts = new LinkedHashMap<String, IRecipeLayoutDrawable<?>>();
        for (String key : model.members(group)) {
            var recipe = recipe(elements.get(key));
            if (recipe != null) layouts.put(key, recipe);
        }
        String target = model.target(group);
        if (!layouts.containsKey(target)) target = layouts.keySet().stream().findFirst().orElse("");
        var root = layouts.remove(target);
        if (root == null) {
            if (existing != null) {
                model.chain(group, "");
                RecipeTreeSession.removeGroup(existing);
            }
            message("no_recipe");
            return;
        }
        var tree = RecipeTree.buildManual(root, null).orElse(null);
        if (tree == null) {
            message("no_recipe");
            return;
        }
        if (existing != null) tree.inheritPinnedInputs(existing.tree);
        // A producer may come before its consumer. Retry unmatched recipes after each expansion.
        boolean expanded;
        do {
            expanded = layouts.values().removeIf(recipe -> tree.addGroupRecipe(recipe, false));
        } while (expanded && !layouts.isEmpty());
        if (!RecipeTreeSession.installManualTree(existing, tree)) {
            message("busy");
            return;
        }
        model.target(group, target);
        model.chain(group, existing == null ? RecipeTreeSession.selectedGroup().id : existing.id);
        if (!layouts.isEmpty() || model.members(group).stream().map(elements::get)
                .filter(java.util.Objects::nonNull).map(element -> element.getBookmark().orElse(null))
                .anyMatch(bookmark -> bookmark instanceof RecipeBookmark<?, ?> r
                    && !tree.containsRecipe(r.getRecipeCategory().getRecipeType().getUid() + "|" + r.getRecipeUid()))) {
            message("partial");
        }
    }
}
