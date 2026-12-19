package com.y271727uy.advancedjei.feature.recipetree.core;

import com.y271727uy.advancedjei.feature.recipetree.core.storage.AsyncFileWriter;
import com.y271727uy.advancedjei.feature.recipetree.core.storage.BookmarkGroupFile;
import com.y271727uy.advancedjei.feature.recipetree.core.storage.BookmarkGroupStorage;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeRef;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTreeNode;
import com.y271727uy.advancedjei.feature.bookmark.BookmarkGroup;
import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.defaults.RecipeTreeDefaults;
import com.y271727uy.advancedjei.feature.recipetree.transfer.RecipeTreeTransfer;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Client-thread bookmark groups and a possible temporary recipe-tree editor. */
public final class RecipeTreeSession {
    private static List<BookmarkGroup> groups = List.of();
    private static BookmarkGroup selected;
    private static RecipeTree temporary;
    private static String pendingIngredient;
    private static String pendingRecipeKey;
    private static Screen resolutionParent;
    private static BookmarkGroupFile storage;
    private static boolean restoring;
    private static boolean suspended;
    private static Object suspendedLevel;
    private static int attempts;
    private static long lastAttempt;
    private static final int MAX_ATTEMPTS = 10;
    private static final long RETRY_NANOS = 500_000_000L;

    private RecipeTreeSession() {}

    public static List<BookmarkGroup> groups() {
        ensureRestored();
        return groups;
    }

    public static BookmarkGroup selectedGroup() {
        ensureRestored();
        return selected;
    }

    public static RecipeTree tree() {
        return temporary != null ? temporary : craftingTree();
    }

    public static RecipeTree craftingTree() {
        var group = selectedGroup();
        return group == null ? null : group.tree;
    }

    public static void selectGroup(BookmarkGroup group) {
        if (group == null || !groups.contains(group)) return;
        if (selected == group && group.id.equals(storage.selectedId)) return;
        if (temporary == null) cancelResolution();
        switchSelection(group);
        saveAndRefresh();
    }

    public static void openGroup(BookmarkGroup group) {
        if (group == null || !groups.contains(group)) return;
        closeTemporary();
        selectGroup(group);
    }

    private static void switchSelection(BookmarkGroup group) {
        if (selected != group) RecipeTreeTransfer.cancel();
        selected = group;
        storage.selectedId = group == null ? "" : group.id;
    }

    public static void moveGroup(BookmarkGroup group, int delta) {
        int from = group == null ? -1 : groups.indexOf(group);
        if (from < 0) return;
        int to = (int) Math.max(0L, Math.min(groups.size() - 1L, (long) from + delta));
        if (from == to) return;
        var ordered = new ArrayList<>(groups);
        ordered.remove(from);
        ordered.add(to, group);
        groups = List.copyOf(ordered);
        // Keep the slots of unavailable groups intact until their recipes return.
        var original = new java.util.LinkedHashMap<>(storage.entries);
        storage.entries.clear();
        var visible = groups.iterator();
        for (String id : original.keySet()) {
            String next = groups.stream().anyMatch(g -> g.id.equals(id)) ? visible.next().id : id;
            storage.entries.put(next, original.get(next));
        }
        saveAndRefresh();
    }

    public static void removeGroup(BookmarkGroup group) {
        remove(group, false);
    }

    private static void remove(BookmarkGroup group, boolean keepEditing) {
        int index = group == null ? -1 : groups.indexOf(group);
        if (index < 0) return;
        groups = groups.stream().filter(g -> g != group).toList();
        storage.entries.remove(group.id);
        if (selected == group) {
            if (temporary == null) cancelResolution();
            switchSelection(groups.isEmpty() ? null : groups.get(Math.min(index, groups.size() - 1)));
        }
        group.tree.setCraftingMode(false);
        if (keepEditing) temporary = group.tree;
        else group.tree.clearCycleAnalysis();
        saveAndRefresh();
    }

    public static boolean addRecipeToSelectedGroup(IRecipeLayoutDrawable<?> layout) {
        return addRecipeToGroup(selectedGroup(), layout);
    }

    public static boolean addRecipeToGroup(BookmarkGroup group, IRecipeLayoutDrawable<?> layout) {
        if (group == null || !groups.contains(group) || isResolving()) return false;
        if (group.tree.addGroupRecipe(layout)) {
            groupChanged(group);
            return true;
        }
        var combined = group.tree.withConsumer(layout).orElse(null);
        if (combined == null) return false;
        return installManualTree(group, combined);
    }

    /** Replacing a linked tree preserves its bookmark identity, position and view preferences. */
    public static boolean installManualTree(BookmarkGroup group, RecipeTree combined) {
        if (combined == null || !combined.manual() || isResolving() || suspended) return false;
        if (group == null) return add(combined);
        if (!groups.contains(group)) return false;
        combined.setCraftingMode(true);
        combined.setBatches(group.tree.batches());
        var replacement = new BookmarkGroup(group.id, combined);
        replacement.rows = group.rows;
        replacement.collapsed = group.collapsed;
        replacement.linked = group.linked;
        replacement.collapsedRecipes.addAll(group.collapsedRecipes);
        var next = new ArrayList<>(groups);
        next.set(next.indexOf(group), replacement);
        groups = List.copyOf(next);
        group.tree.clearCycleAnalysis();
        if (selected == group) switchSelection(replacement);
        saveAndRefresh();
        return true;
    }

    public static void groupChanged(BookmarkGroup group) {
        if (group == null || !groups.contains(group)) return;
        if (selected == group) RecipeTreeTransfer.cancel();
        persistGroup(group);
        RecipeTreeFavorites.refreshNow();
    }

    public static boolean setGoal(IRecipeLayoutDrawable<?> layout) {
        var replacement = RecipeTree.build(layout).orElse(null);
        if (replacement == null) return false;
        ensureRestored();
        closeTemporary();
        temporary = replacement;
        return true;
    }

    public static boolean startChain(IRecipeLayoutDrawable<?> layout, ItemStack output) {
        return !isResolving() && add(RecipeTree.build(layout, output).orElse(null));
    }

    public static boolean startManualChain(IRecipeLayoutDrawable<?> layout, ItemStack output) {
        return !isResolving() && add(RecipeTree.buildManual(layout, output).orElse(null));
    }

    private static boolean add(RecipeTree tree) {
        if (tree == null || suspended) return false;
        ensureRestored();
        if (storage == null) return false;
        if (temporary == tree) temporary = null;
        closeTemporary();
        tree.setCraftingMode(true);
        var group = new BookmarkGroup(tree);
        var next = new ArrayList<>(groups);
        next.add(group);
        groups = List.copyOf(next);
        switchSelection(group);
        saveAndRefresh();
        return true;
    }

    public static void clear() {
        if (temporary != null) closeTemporary();
        else removeGroup(selectedGroup());
    }

    private static void closeTemporary() {
        cancelResolution();
        if (temporary != null) temporary.clearCycleAnalysis();
        temporary = null;
    }

    public static void setCraftingMode(boolean enabled) {
        if (enabled && temporary != null) add(temporary);
        else if (!enabled && temporary == null) remove(selectedGroup(), true);
    }

    public static void restoreCraftingTree() {
        if (selectedGroup() != null) closeTemporary();
    }

    public static void suspendForRuntimeReload() {
        if (suspended) return;
        suspended = true;
        suspendedLevel = Minecraft.getInstance().level;
        RecipeTreeTransfer.cancel();
        cancelResolution();
        persist();
        AsyncFileWriter.flush();
        for (var group : groups) group.tree.clearCycleAnalysis();
        if (temporary != null) temporary.clearCycleAnalysis();
        groups = List.of();
        selected = null;
    }

    public static void resumeAfterRuntimeReload() {
        if (!suspended) return;
        suspended = false;
        if (suspendedLevel == null || suspendedLevel != Minecraft.getInstance().level) {
            temporary = null;
            storage = null;
        } else if (temporary != null) {
            try {
                temporary.rebuild();
            } catch (RuntimeException ignored) {
                temporary = null;
            }
        }
        suspendedLevel = null;
        attempts = 0;
        ensureRestored();
        RecipeTreeFavorites.refreshNow();
    }

    public static void beginResolution(RecipeTreeNode node, Screen parent) {
        pendingIngredient = node == null ? null : node.ingredientKey();
        pendingRecipeKey = node == null || node.recipe() == null ? null : node.recipe().ref().key();
        resolutionParent = pendingIngredient == null ? null : parent;
    }

    public static void cancelResolution() {
        pendingIngredient = null;
        pendingRecipeKey = null;
        resolutionParent = null;
    }

    public static boolean isResolving() {
        return pendingIngredient != null && tree() != null;
    }

    public static boolean canResolve(IRecipeLayoutDrawable<?> layout) {
        return isResolving() && RecipeLookup.snapshot(layout)
            .map(snapshot -> snapshot.produces(pendingIngredient)).orElse(false);
    }

    public static boolean isCurrentResolution(IRecipeLayoutDrawable<?> layout) {
        return pendingRecipeKey != null && canResolve(layout) && RecipeLookup.snapshot(layout)
            .map(snapshot -> snapshot.ref().key().equals(pendingRecipeKey)).orElse(false);
    }

    public static boolean resolve(IRecipeLayoutDrawable<?> layout) {
        if (!canResolve(layout)) return false;
        var ref = RecipeLookup.snapshot(layout).orElseThrow().ref();
        if (ref.key().equals(pendingRecipeKey)) tree().clearResolution(pendingIngredient);
        else tree().resolve(pendingIngredient, ref);
        pendingIngredient = null;
        pendingRecipeKey = null;
        savePersistentState();
        return true;
    }

    public static boolean selectInput(RecipeTreeNode node, ItemStack stack) {
        var tree = tree();
        if (tree == null || node == null || stack == null || stack.isEmpty()) return false;
        String key = IngredientKeys.ingredientKey(stack);
        if (node.alternatives().stream().noneMatch(item -> IngredientKeys.ingredientKey(item).equals(key))) return false;
        tree.selectInput(node, stack);
        savePersistentState();
        return true;
    }

    public static Screen takeResolutionParent() {
        Screen parent = resolutionParent;
        resolutionParent = null;
        return parent;
    }

    public static void clearResolution(RecipeTreeNode node) {
        var tree = tree();
        if (tree == null || node == null) return;
        tree.clearResolution(node.ingredientKey());
        savePersistentState();
    }

    public static void clearInputSelection(RecipeTreeNode node) {
        var tree = tree();
        if (tree == null || node == null) return;
        tree.clearInputSelection(node);
        savePersistentState();
    }

    public static boolean autoResolve(RecipeTreeNode node) {
        var tree = tree();
        if (tree == null || node == null) return false;
        String wantedKey = node.ingredientKey();
        for (RecipeRef ref : RecipeLookup.candidates(node.stack())) {
            if (RecipeTreeDefaults.isExcludedFromAutomaticSelection(ref.registryId())) continue;
            RecipeSnapshot snapshot = RecipeLookup.snapshot(ref);
            if (snapshot != null && snapshot.produces(wantedKey)) {
                tree.resolve(wantedKey, snapshot.ref());
                savePersistentState();
                return true;
            }
        }
        return false;
    }

    public static void refreshDefaults() {
        if (suspended) return;
        if (temporary != null && !temporary.manual()) temporary.rebuild();
        if (!groups.isEmpty()) {
            boolean rebuilt = false;
            for (var group : groups) {
                if (!group.tree.manual()) {
                    if (!rebuilt) {
                        RecipeTreeTransfer.cancel();
                        rebuilt = true;
                    }
                    group.tree.rebuild();
                }
            }
            if (rebuilt) saveAndRefresh();
        }
    }

    public static void savePersistentState() {
        if (temporary == null) groupChanged(selected);
    }

    private static void saveAndRefresh() {
        persist();
        RecipeTreeFavorites.refreshNow();
    }

    private static void persistGroup(BookmarkGroup group) {
        if (storage == null || restoring || group == null) return;
        storage.selectedId = selected == null ? "" : selected.id;
        storage.entries.put(group.id, BookmarkGroupStorage.snapshot(group));
        storage.save();
    }

    private static void persist() {
        if (storage == null || restoring) return;
        for (var group : groups) {
            storage.entries.put(group.id, BookmarkGroupStorage.snapshot(group));
        }
        storage.save();
    }

    private static void ensureRestored() {
        if (restoring || suspended || Minecraft.getInstance().level == null
            || DirectoryRecipePlugin.getJeiRuntime() == null
            || mezz.jei.common.Internal.getOptionalJeiRuntime().isEmpty()) return;
        if (storage == null) storage = BookmarkGroupStorage.load();
        if (groups.size() == storage.entries.size() || attempts >= MAX_ATTEMPTS) return;
        long now = System.nanoTime();
        if (attempts > 0 && now - lastAttempt < RETRY_NANOS) return;
        lastAttempt = now;
        restoring = true;
        boolean changed = false;
        try {
            attempts++;
            Map<String, BookmarkGroup> existing = new HashMap<>();
            for (var group : groups) existing.put(group.id, group);
            var ordered = new ArrayList<BookmarkGroup>();
            for (var entry : storage.entries.entrySet()) {
                var group = existing.get(entry.getKey());
                if (group == null) {
                    try {
                        group = BookmarkGroupStorage.restore(entry.getValue());
                    } catch (RuntimeException ignored) {
                        // A missing mod or broken recipe cannot block the other groups.
                    }
                }
                if (group != null) ordered.add(group);
            }
            changed = ordered.size() != groups.size();
            groups = List.copyOf(ordered);
            if (changed && !groups.isEmpty()) {
                var desired = groups.stream().filter(group -> group.id.equals(storage.selectedId))
                    .findFirst().orElse(selected == null ? groups.get(0) : selected);
                if (selected == null) {
                    selected = desired;
                    if (storage.selectedId.isBlank()) storage.selectedId = selected.id;
                } else if (desired != selected && !isResolving()) {
                    switchSelection(desired);
                }
            }
        } finally {
            restoring = false;
        }
        if (changed) {
            if (storage.legacy) persist();
            RecipeTreeFavorites.refreshNow();
        }
    }
}
