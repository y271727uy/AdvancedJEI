package com.y271727uy.advancedjei.feature.bookmark;

import com.y271727uy.advancedjei.config.Config;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.gui.bookmarks.BookmarkList;
import mezz.jei.gui.bookmarks.IBookmark;
import mezz.jei.gui.bookmarks.IngredientBookmark;
import mezz.jei.gui.bookmarks.RecipeBookmark;
import mezz.jei.gui.overlay.elements.IElement;
import net.minecraft.core.registries.BuiltInRegistries;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Client-side projection of JEI bookmarks. The JEI list remains the owner of every native element. */
public final class NativeBookmarks {
    private static NativeLayout layout;
    private static BookmarkList owner;
    private static List<IElement<?>> raw = List.of(), display = List.of();
    private static List<String> visible = List.of();
    private static final Map<String, IElement<?>> elements = new LinkedHashMap<>();
    private static final Map<Object, String> keys = new IdentityHashMap<>();
    private static long revision, rendered = -1;
    private static int width;

    private NativeBookmarks() {}

    public static void clearRuntime() {
        NativeChains.clearPending();
        owner = null;
        layout = null;
        raw = display = List.of();
        visible = List.of();
        keys.clear();
        elements.clear();
        rendered = -1;
        revision++;
    }

    private static String identity(IBookmark bookmark) {
        if (bookmark instanceof RecipeBookmark<?, ?> recipe) {
            return "recipe|" + recipe.getRecipeCategory().getRecipeType().getUid() + "|" + recipe.getRecipeUid()
                + "|" + ingredient(recipe.getRecipeOutput());
        }
        return bookmark instanceof IngredientBookmark<?> item ? ingredient(item.getIngredient()) : "";
    }

    private static String ingredient(ITypedIngredient<?> typed) {
        return typed.getItemStack().map(item -> "item|" + BuiltInRegistries.ITEM.getKey(item.getItem())
                + "|" + (item.hasTag() ? item.getTag() : ""))
            .orElseGet(() -> FluidRecipeIntegration.fluid(typed).map(fluid -> "fluid|"
                + BuiltInRegistries.FLUID.getKey(fluid.getFluid()) + "|" + (fluid.hasTag() ? fluid.getTag() : ""))
                .orElse(""));
    }

    private static void index(List<IElement<?>> list) {
        raw = List.copyOf(list);
        keys.clear();
        elements.clear();
        var collisions = new HashSet<String>();
        for (var element : raw) {
            String id = element.getBookmark().map(NativeBookmarks::identity).orElse("");
            if (id.isEmpty() || collisions.contains(id)) continue;
            var previous = elements.putIfAbsent(id, element);
            if (previous != null) {
                keys.remove(previous);
                elements.remove(id);
                collisions.add(id);
            } else keys.put(element, id);
        }
        revision++;
        rendered = -1;
    }

    public static List<IElement<?>> project(BookmarkList list, List<IElement<?>> source) {
        if (!Config.RECIPE_TREE_ENABLED.get()) return source;
        if (owner != list) {
            clearRuntime();
            owner = list;
            layout = NativeLayout.load(Config.directory().resolve("bookmark_groups.json"));
        }
        if (raw.size() != source.size()) index(source);
        else {
            for (int i = 0; i < raw.size(); i++) {
                if (raw.get(i) != source.get(i)) {
                    index(source);
                    break;
                }
            }
        }
        int columns = RecipeTreeFavorites.bookmarkColumns();
        if (rendered == layout.revision() && width == columns) return display;
        var ordered = layout.order(List.copyOf(elements.keySet()));
        var next = new ArrayList<IElement<?>>();
        var ids = new ArrayList<String>();
        boolean hasRowBreaks = false;
        String previous = "";
        // Unsupported elements stay in their original positions until a custom layout exists.
        if (!layout.customOrder() && layout.groups().isEmpty()) {
            next.addAll(raw);
            ids.addAll(elements.keySet());
        } else {
            for (var item : raw) if (!keys.containsKey(item)) next.add(item);
            for (String id : ordered) {
                String group = layout.groupOf(id);
                if (!group.equals(previous)) {
                    while (next.size() % columns != 0) {
                        next.add(RecipeTreeFavorites.createRowBreak());
                        hasRowBreaks = true;
                    }
                } else if (!group.isEmpty() && layout.collapsed(group)) continue;
                previous = group;
                next.add(elements.get(id));
                ids.add(id);
            }
        }
        display = RecipeTreeFavorites.wrapWithRowBreaks(next, hasRowBreaks);
        visible = List.copyOf(ids);
        rendered = layout.revision();
        width = columns;
        revision++;
        return display;
    }

    public static List<IElement<?>> all(BookmarkList list) {
        if (owner != list || !Config.RECIPE_TREE_ENABLED.get()) {
            var result = list.getElements();
            if (owner != list || !Config.RECIPE_TREE_ENABLED.get()) return result;
        }
        return raw;
    }

    public static int projectedCount(BookmarkList list) {
        list.getElements();
        return display.size();
    }

    public static String key(Object element) { return keys.getOrDefault(element, ""); }
    public static long revision() { return revision; }
    public static List<String> visibleKeys() { return visible; }
    public static String groupOf(String key) { return layout == null ? "" : layout.groupOf(key); }
    public static String target(String group) { return layout == null ? "" : layout.target(group); }
    public static boolean collapsed(String group) { return layout != null && layout.collapsed(group); }
    public static boolean linked(String group) { return layout != null && NativeChains.find(layout, group) != null; }

    private static void edit(Consumer<NativeLayout> operation) {
        if (layout == null || owner == null) return;
        long before = layout.revision();
        var links = NativeChains.snapshot(layout);
        operation.accept(layout);
        if (before == layout.revision()) return;
        NativeChains.reconcile(layout, links, elements);
        refresh();
    }

    static void refresh() {
        rendered = -1;
        owner.getElements();
        owner.notifyListenersOfChange();
    }

    static List<String> range(List<String> order, String first, String last, String endFirst, String endLast, String group) {
        return layout == null ? List.of() : layout.range(order, first, last, endFirst, endLast, group);
    }

    public static void create(List<String> ids) { edit(model -> model.create(ids)); }
    public static void move(List<String> ids, String group, String before) { edit(model -> model.move(ids, group, before)); }
    public static void moveGroup(String group, String before) { edit(model -> model.moveGroup(group, before)); }
    public static void dissolve(String group) { edit(model -> model.dissolve(group)); }
    public static void toggleFold(String group) { edit(model -> model.toggleFold(group)); }
    public static String removalKey(IBookmark bookmark) {
        if (layout == null || !layout.customOrder()) return "";
        // JEI may call remove with a newly constructed, equal bookmark rather than its stored instance.
        for (var element : raw) {
            if (element.getBookmark().filter(bookmark::equals).isPresent()) return key(element);
        }
        return "";
    }

    public static void removed(String id) {
        if (!id.isEmpty()) edit(model -> model.forget(id));
    }

    static java.util.Optional<net.minecraft.network.chat.Component> targetName(String group) {
        var element = elements.get(target(group));
        if (element == null) return java.util.Optional.empty();
        var typed = element.getTypedIngredient();
        return typed.getItemStack().map(stack -> stack.getHoverName())
            .or(() -> FluidRecipeIntegration.fluid(typed).map(fluid -> fluid.getDisplayName()));
    }

    static void cycleTarget(String group) {
        if (layout == null || group.isEmpty()) return;
        String id = layout.nextTarget(group, key -> NativeChains.recipe(elements.get(key)) != null);
        if (id.isEmpty()) {
            NativeChains.message("no_recipe");
            return;
        }
        edit(model -> model.target(group, id));
    }

    public static void toggleChain(String group) {
        if (layout == null || !layout.groups().contains(group)) return;
        NativeChains.toggle(layout, group, elements);
        refresh();
    }

    public static void attach(String id, BookmarkGroup group) {
        var recipe = NativeChains.recipe(elements.get(id));
        if (recipe == null) NativeChains.message("unmatched");
        else RecipeTreeSession.addRecipeToGroup(group, recipe, ok -> NativeChains.message(ok ? "added" : "unmatched"));
    }

    /** JEI's unmodified drag reports a projected index after removal, not a raw bookmark index. */
    public static boolean drop(IBookmark bookmark, int index) {
        if (layout == null || !Config.RECIPE_TREE_ENABLED.get()) return false;
        if (index < 0 || index >= display.size()) return true;
        if (!layout.customOrder() && layout.groups().isEmpty()) return false;
        String id = key(bookmark.getElement());
        String hit = key(display.get(index));
        if (hit.isEmpty() || id.isEmpty() || id.equals(hit)) return true;
        String group = groupOf(hit);
        int next = visible.indexOf(hit) + 1;
        String before = hit;
        if (visible.indexOf(id) < next - 1) {
            before = next < visible.size() && group.equals(groupOf(visible.get(next))) ? visible.get(next) : "";
        }
        move(List.of(id), group, before);
        return true;
    }
}
