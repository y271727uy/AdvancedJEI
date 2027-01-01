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

import com.y271727uy.advancedjei.feature.recipetree.core.FrameQueue;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.CandidateSupply;
import java.util.ArrayDeque;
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
        if (existing == null) {
            if (pending.remove(group) == null) rebuild(model, group, null, elements);
        }
        else {
            pending.remove(group);
            model.chain(group, "");
            RecipeTreeSession.removeGroup(existing);
        }
    }

    private static final Map<String, Object> pending = new LinkedHashMap<>();

    static void clearPending() {
        pending.clear();
    }

    private static void rebuild(NativeLayout model, String group, BookmarkGroup existing, Map<String, IElement<?>> elements) {
        var job = new LinkJob(model, group, existing, elements);
        pending.put(group, job.token);
        RecipeTreeSession.buildLinkedGroup(existing, job, job::publish);
    }

    /** Gather layouts in slices, then retry unmatched producers after their consumers have been attached. */
    private static final class LinkJob implements FrameQueue.Job<RecipeTree> {
        final Object token = new Object();
        final NativeLayout model;
        final String group, originalTarget;
        final BookmarkGroup existing;
        final Map<String, IElement<?>> elements;
        final Set<String> members;
        final ArrayDeque<String> unread;
        final Map<String, RecipeSnapshot> snapshots = new LinkedHashMap<>();
        final long generation = CandidateSupply.recipeGeneration();
        final ArrayDeque<String> pass = new ArrayDeque<>();
        boolean progressed, failed, foundLayout;
        long checkedRevision = Long.MIN_VALUE;
        String target, attaching;
        RecipeTree.Opening step;
        RecipeTree tree;

        LinkJob(NativeLayout model, String group, BookmarkGroup existing, Map<String, IElement<?>> elements) {
            this.model = model;
            this.group = group;
            this.existing = existing;
            this.elements = elements;
            originalTarget = model.target(group);
            members = recipes(model, group);
            unread = new ArrayDeque<>(model.members(group).stream().filter(members::contains).toList());
        }

        public boolean obsolete() {
            return failed || outdated();
        }

        private boolean outdated() {
            if (pending.get(group) != token || generation != CandidateSupply.recipeGeneration()) return true;
            if (checkedRevision == model.revision()) return false;
            if (!model.groups().contains(group) || !originalTarget.equals(model.target(group))
                    || !members.equals(recipes(model, group))) return true;
            checkedRevision = model.revision();
            return false;
        }

        public RecipeTree advance() {
            long deadline = System.nanoTime() + 2_000_000L;
            while (!unread.isEmpty()) {
                String id = unread.remove();
                var layout = recipe(elements.get(id));
                if (layout != null) {
                    foundLayout = true;
                    RecipeLookup.snapshot(layout).ifPresent(data -> snapshots.put(id, data));
                }
                if (System.nanoTime() >= deadline) return null;
            }
            if (step == null && tree == null) {
                target = snapshots.containsKey(originalTarget) ? originalTarget : snapshots.keySet().stream().findFirst().orElse("");
                var root = snapshots.remove(target);
                if (root == null || root.outputs().isEmpty()) {
                    failed = true;
                    return null;
                }
                step = RecipeTree.manualOpening(root);
                if (existing != null) step.inheritPinnedInputs(existing.tree);
                pass.addAll(snapshots.keySet());
            }
            while (step == null) {
                if (pass.isEmpty()) {
                    if (!progressed || snapshots.isEmpty()) return tree;
                    progressed = false;
                    pass.addAll(snapshots.keySet());
                }
                attaching = pass.remove();
                step = tree.producerEdit(snapshots.get(attaching), false);
                if (System.nanoTime() >= deadline) return null;
            }
            var completed = step.advance(deadline);
            if (completed == null) return null;
            if (step.valid()) {
                tree = completed;
                if (attaching != null) {
                    snapshots.remove(attaching);
                    progressed = true;
                }
            }
            step = null;
            return null;
        }

        void publish(RecipeTree result) {
            boolean stale = outdated();
            if (!pending.remove(group, token) || stale) return;
            if (failed) {
                if (!foundLayout && existing != null) {
                    model.chain(group, "");
                    RecipeTreeSession.removeGroup(existing);
                    NativeBookmarks.refresh();
                }
                message("no_recipe");
                return;
            }
            if (result == null || !RecipeTreeSession.installManualTree(existing, result)) {
                message("busy");
                return;
            }
            model.target(group, target);
            model.chain(group, existing == null ? RecipeTreeSession.selectedGroup().id : existing.id);
            NativeBookmarks.refresh();
            if (!snapshots.isEmpty() || members.stream().map(elements::get)
                    .filter(java.util.Objects::nonNull).map(element -> element.getBookmark().orElse(null))
                    .anyMatch(bookmark -> bookmark instanceof RecipeBookmark<?, ?> r
                        && !result.containsRecipe(r.getRecipeCategory().getRecipeType().getUid() + "|" + r.getRecipeUid()))) {
                message("partial");
            }
        }
    }
}
