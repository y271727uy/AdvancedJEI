package com.y271727uy.advancedjei.feature.recipetree.core;

import com.y271727uy.advancedjei.feature.recipetree.core.storage.AsyncFileWriter;
import com.y271727uy.advancedjei.feature.recipetree.core.storage.BookmarkGroupFile;
import com.y271727uy.advancedjei.feature.recipetree.core.storage.BookmarkGroupStorage;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeRef;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Analysis;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.CandidateSupply;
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
import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Client-thread bookmark groups and a possible temporary recipe-tree editor. */
public final class RecipeTreeSession {
    private static List<BookmarkGroup> groups = List.of();
    private static BookmarkGroup selected;
    private static RecipeTree temporary;
    private record Resolution(String ingredient, String previous) {}
    private static Resolution pending;
    private static Screen resolutionParent;
    private static BookmarkGroupFile storage;
    private static CompletableFuture<BookmarkGroupFile> loading;
    private static RestorePass restoring;
    private static boolean suspended;
    private static Object suspendedLevel;
    private static int attempts;
    private static long lastAttempt;
    private static final int MAX_ATTEMPTS = 10;
    private static final long RETRY_NANOS = 500_000_000L;

    private static final FrameQueue<RecipeTree, RecipeTree> requests = new FrameQueue<>();
    private static long navigationVersion;

    private static void enqueue(RecipeTree target, Supplier<? extends FrameQueue.Job<RecipeTree>> start,
                                Consumer<RecipeTree> finish, boolean editor) {
        if (!suspended) requests.add(Minecraft.getInstance().level, target, start, finish, editor);
    }

    public static boolean rebuilding(RecipeTree tree) {
        return requests.contains(tree);
    }

    public static void cancelEditor(RecipeTree tree) {
        requests.cancelEditor(tree);
    }

    private static final java.util.LinkedHashSet<RecipeTree> analyses = new java.util.LinkedHashSet<>();

    /** The last complete snapshot remains readable during a stock-only refresh. */
    public static Analysis analysis(RecipeTree tree) {
        if (!tree.analysisCurrent()) analyses.add(tree);
        return tree.latestAnalysis();
    }

    private static boolean advanceAnalysis() {
        if (analyses.isEmpty()) return false;
        var tree = analyses.iterator().next();
        analyses.remove(tree);
        if (tree != temporary && groups.stream().noneMatch(group -> group.tree == tree)) return false;
        if (!tree.advanceAnalysis(System.nanoTime() + 2_000_000L)) analyses.add(tree);
        else RecipeTreeFavorites.refreshNow();
        return true;
    }

    public static void advanceFrame() {
        if (suspended || Minecraft.getInstance().level == null) {
            requests.clear();
            analyses.clear();
            restoring = null;
            return;
        }
        if (RecipeTreeTransfer.advancePreparation()) return;
        if (restoring != null && restoring.obsolete()) {
            restoring = null;
            attempts = 0;
        }
        ensureRestored();
        if (loading != null) return;
        if (requests.isEmpty()) {
            if (!advanceAnalysis() && restoring != null) restoring.advance();
            return;
        }
        requests.advance(Minecraft.getInstance().level,
            target -> target == temporary || groups.stream().anyMatch(group -> group.tree == target),
            error -> com.mojang.logging.LogUtils.getLogger().warn("Recipe tree expansion failed", error));
    }

    public static void buildLinkedGroup(BookmarkGroup group, FrameQueue.Job<RecipeTree> job, Consumer<RecipeTree> done) {
        enqueue(group == null ? null : group.tree, () -> job, done, false);
    }

    private static void edit(RecipeTree target, Supplier<? extends FrameQueue.Job<RecipeTree>> start, boolean editor) {
        Supplier<? extends FrameQueue.Job<RecipeTree>> starter = !editor ? start : () -> {
            var job = start.get();
            if (job instanceof RecipeTree.Opening opening) opening.foreground();
            else if (job instanceof RecipeTree.LookupJob lookup) lookup.foreground();
            return job;
        };
        enqueue(target, starter, result -> {
            if (result == null || !target.adopt(result)) return;
            groups.stream().filter(group -> group.tree == target).findFirst().ifPresent(RecipeTreeSession::groupChanged);
        }, editor);
    }

    public static boolean refreshLimits(RecipeTree target) {
        if (!rebuilding(target) && target.limitsChanged()) edit(target, target::edit, false);
        return rebuilding(target);
    }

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
        navigationVersion++;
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
        navigationVersion++;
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

    public static void addRecipeToGroup(BookmarkGroup group, IRecipeLayoutDrawable<?> layout, Consumer<Boolean> done) {
        var recipe = RecipeLookup.snapshot(layout).orElse(null);
        if (recipe == null || group == null || !groups.contains(group) || isResolving() || suspended) {
            done.accept(false);
            return;
        }
        enqueue(group.tree, () -> group.tree.attachment(recipe), result -> {
            boolean added = false;
            if (result != null && groups.contains(group)) {
                if (group.tree.adopt(result)) {
                    groupChanged(group);
                    added = true;
                } else added = installManualTree(group, result);
            }
            done.accept(added);
        }, false);
    }

    public static void removeRecipe(BookmarkGroup group, String key) {
        enqueue(group.tree, () -> group.tree.removeRecipe(key), result -> {
            if (result != null && groups.contains(group) && group.tree.adopt(result)) {
                group.collapsedRecipes.remove(key);
                groupChanged(group);
            }
        }, false);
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

    public static void setGoal(RecipeTree replacement) {
        navigationVersion++;
        ensureRestored();
        closeTemporary();
        temporary = replacement;
    }

    public static boolean startChain(IRecipeLayoutDrawable<?> layout, ItemStack output) {
        return startChain(layout, output, false);
    }

    public static boolean startManualChain(IRecipeLayoutDrawable<?> layout, ItemStack output) {
        return startChain(layout, output, true);
    }

    private static boolean startChain(IRecipeLayoutDrawable<?> layout, ItemStack output, boolean manual) {
        if (isResolving() || suspended || Minecraft.getInstance().level == null) return false;
        return startChain(RecipeTree.open(layout, output, manual).orElse(null),
            Component.translatable("advancedjei.chain.create_failed"));
    }

    public static boolean startChain(FrameQueue.Job<RecipeTree> job, Component failure) {
        if (job == null || isResolving() || suspended || Minecraft.getInstance().level == null) return false;
        ensureRestored();
        if (storage == null && loading == null) return false;
        var user = Minecraft.getInstance().player;
        if (user != null) user.displayClientMessage(Component.translatable("advancedjei.chain.creating"), true);
        long navigation = navigationVersion;
        enqueue(null, () -> job, result -> {
            boolean activate = navigation == navigationVersion && !isResolving();
            boolean created = result != null && add(result, activate);
            var player = Minecraft.getInstance().player;
            if (player != null) player.displayClientMessage(created
                ? Component.translatable("advancedjei.chain.created") : failure, true);
        }, false);
        return true;
    }

    private static boolean add(RecipeTree tree) {
        navigationVersion++;
        return add(tree, true);
    }

    private static boolean add(RecipeTree tree, boolean activate) {
        if (tree == null || suspended) return false;
        ensureRestored();
        if (storage == null) return false;
        if (activate) {
            if (temporary == tree) temporary = null;
            closeTemporary();
        }
        tree.setCraftingMode(true);
        var group = new BookmarkGroup(tree);
        var next = new ArrayList<>(groups);
        next.add(group);
        groups = List.copyOf(next);
        if (activate) switchSelection(group);
        saveAndRefresh();
        return true;
    }

    public static void clear() {
        navigationVersion++;
        if (temporary != null) closeTemporary();
        else removeGroup(selectedGroup());
    }

    private static void closeTemporary() {
        cancelResolution();
        if (temporary != null) temporary.clearCycleAnalysis();
        temporary = null;
    }

    public static void setCraftingMode(boolean enabled) {
        navigationVersion++;
        if (enabled && temporary != null) add(temporary);
        else if (!enabled && temporary == null) remove(selectedGroup(), true);
    }

    public static void restoreCraftingTree() {
        if (selectedGroup() != null) closeTemporary();
    }

    public static void suspendForRuntimeReload() {
        if (suspended) return;
        requests.clear();
        analyses.clear();
        restoring = null;
        loading = null;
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
            edit(temporary, temporary::edit, false);
        }
        suspendedLevel = null;
        attempts = 0;
        ensureRestored();
        RecipeTreeFavorites.refreshNow();
    }

    public static void beginResolution(ItemStack target, String currentRecipeKey, Screen parent) {
        navigationVersion++;
        pending = new Resolution(IngredientKeys.ingredientKey(target), currentRecipeKey);
        resolutionParent = parent;
    }

    public static void cancelResolution() {
        pending = null;
        resolutionParent = null;
    }

    public static boolean isResolving() {
        return pending != null && tree() != null;
    }

    public static boolean canResolve(IRecipeLayoutDrawable<?> layout) {
        return isResolving() && RecipeLookup.snapshot(layout)
            .map(snapshot -> snapshot.produces(pending.ingredient)).orElse(false);
    }

    public static boolean isCurrentResolution(IRecipeLayoutDrawable<?> layout) {
        return pending != null && pending.previous != null && canResolve(layout) && RecipeLookup.snapshot(layout)
            .map(snapshot -> snapshot.ref().key().equals(pending.previous)).orElse(false);
    }

    public static boolean resolve(IRecipeLayoutDrawable<?> layout) {
        if (!canResolve(layout)) return false;
        var ref = RecipeLookup.snapshot(layout).orElseThrow().ref();
        var target = tree();
        var key = pending.ingredient;
        var choice = ref.key().equals(pending.previous) ? "" : ref.key();
        edit(target, () -> target.resolution(key, choice), true);
        pending = null;
        return true;
    }

    public static boolean selectInput(RecipeTreeNode node, ItemStack stack) {
        var tree = tree();
        if (tree == null || node == null || stack == null || stack.isEmpty()) return false;
        String key = IngredientKeys.ingredientKey(stack);
        if (node.alternatives().stream().noneMatch(item -> IngredientKeys.ingredientKey(item).equals(key))) return false;
        var chosen = com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks.copyStack(stack);
        edit(tree, () -> tree.inputEdit(node, chosen), true);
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
        edit(tree, () -> tree.resolution(node.ingredientKey(), ""), true);
    }

    public static void clearInputSelection(RecipeTreeNode node) {
        var tree = tree();
        if (tree == null || node == null) return;
        edit(tree, () -> tree.inputEdit(node, null), true);
    }

    public static boolean autoResolve(RecipeTreeNode node) {
        var tree = tree();
        if (tree == null || node == null) return false;
        String wantedKey = node.ingredientKey();
        edit(tree, () -> new RecipeTree.LookupJob(node.stack(), choices -> {
            for (RecipeRef ref : choices) {
                if (RecipeTreeDefaults.isExcludedFromAutomaticSelection(ref.registryId())) continue;
                RecipeSnapshot snapshot = RecipeLookup.snapshot(ref);
                if (snapshot != null && snapshot.produces(wantedKey))
                    return tree.resolution(wantedKey, snapshot.ref().key());
            }
            return null;
        }), true);
        return true;
    }

    public static void refreshDefaults() {
        if (suspended) return;
        if (temporary != null && !temporary.manual()) edit(temporary, temporary::edit, false);
        for (var group : groups) {
            if (!group.tree.manual()) {
                if (group == selected) RecipeTreeTransfer.cancel();
                edit(group.tree, group.tree::edit, false);
            }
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
        if (storage == null || group == null) return;
        storage.selectedId = selected == null ? "" : selected.id;
        storage.entries.put(group.id, BookmarkGroupStorage.snapshot(group));
        storage.save();
    }

    private static void persist() {
        if (storage == null) return;
        for (var group : groups) {
            storage.entries.put(group.id, BookmarkGroupStorage.snapshot(group));
        }
        storage.save();
    }

    private static void ensureRestored() {
        if (restoring != null || suspended || Minecraft.getInstance().level == null
            || DirectoryRecipePlugin.getJeiRuntime() == null
            || mezz.jei.common.Internal.getOptionalJeiRuntime().isEmpty()) return;
        if (storage == null) {
            if (loading == null) loading = BookmarkGroupStorage.loadAsync();
            if (!loading.isDone()) return;
            storage = loading.join();
            loading = null;
        }
        if (groups.size() == storage.entries.size() || attempts >= MAX_ATTEMPTS) return;
        if (attempts > 0 && System.nanoTime() - lastAttempt < RETRY_NANOS) return;
        attempts++;
        restoring = new RestorePass();
    }

    // Stage missing groups only. Live edits remain writable, and disk entries without a usable
    // recipe retain their original slots. Never hold an iterator across user edits.
    private static final class RestorePass {
        private final Object level = Minecraft.getInstance().level;
        private final long recipes = CandidateSupply.recipeGeneration();
        private final ArrayDeque<String> remaining;
        private final Map<String, BookmarkGroup> ready = new HashMap<>();
        private RecipeTree.LookupJob opening;
        private RecipeTree expanded;

        RestorePass() {
            var known = new java.util.HashSet<String>();
            for (var group : groups) known.add(group.id);
            remaining = storage.missingGroups(known);
        }

        boolean obsolete() {
            return level != Minecraft.getInstance().level || recipes != CandidateSupply.recipeGeneration();
        }

        void advance() {
            String id = remaining.peek();
            if (id != null) {
                var data = storage.entries.get(id);
                try {
                    if (data != null && opening == null) opening = BookmarkGroupStorage.beginRestore(data);
                    if (data != null && opening != null && !opening.obsolete()) {
                        if (expanded == null) {
                            expanded = opening.advance();
                            return;
                        }
                        if (opening.inputsChanged()) {
                            opening = null;
                            expanded = null;
                            return;
                        }
                        if (!expanded.advanceAnalysis(System.nanoTime() + 2_000_000L)) return;
                        var group = BookmarkGroupStorage.finishRestore(data, expanded);
                        if (group != null) ready.put(id, group);
                    }
                } catch (RuntimeException ignored) {
                    // A broken mod recipe must not prevent later groups from loading.
                }
                remaining.remove();
                opening = null;
                expanded = null;
            }
            boolean finished = remaining.isEmpty();
            if (finished) {
                restoring = null;
                lastAttempt = System.nanoTime();
            }
            if (!ready.isEmpty() && (finished || ready.containsKey(storage.selectedId))) publish();
        }

        private void publish() {
            groups = storage.mergeGroups(ready, groups, group -> group.id);
            var desired = groups.stream().filter(group -> group.id.equals(storage.selectedId)).findFirst().orElse(null);
            ready.clear();
            if (selected == null && !groups.isEmpty()) {
                selected = desired == null ? groups.get(0) : desired;
                if (storage.selectedId.isBlank()) storage.selectedId = selected.id;
            } else if (desired != null && desired != selected && !isResolving()) {
                switchSelection(desired);
            }
            if (storage.legacy) persist();
            RecipeTreeFavorites.refreshNow();
        }
    }
}
