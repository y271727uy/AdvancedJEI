package com.y271727uy.advancedjei.feature.recipetree.bookmark;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.advancedjei.input.AdvancedKeys;

import com.y271727uy.advancedjei.feature.recipetree.core.model.Cost;
import com.y271727uy.advancedjei.feature.recipetree.core.model.CraftStep;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeRef;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTreeNode;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.TreeInventory;

import com.y271727uy.advancedjei.feature.bookmark.BookmarkGroup;
import com.y271727uy.advancedjei.feature.bookmark.NativeBookmarks;
import com.y271727uy.advancedjei.feature.bookmark.navigation.RecipeBookmarkNavigationContext;
import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import com.y271727uy.advancedjei.feature.recipetree.integration.JeiTooltipIntegration;
import com.y271727uy.advancedjei.feature.recipetree.transfer.RecipeTreeTransfer;


import com.y271727uy.advancedjei.integration.jei.JeiReflectionIntegration;
import com.y271727uy.advancedjei.config.Config;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.ingredients.IIngredientRenderer;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.api.runtime.IRecipesGui;
import mezz.jei.common.gui.JeiTooltip;
import mezz.jei.common.Internal;
import mezz.jei.common.input.IInternalKeyMappings;
import mezz.jei.common.input.UserInput;
import mezz.jei.common.input.interaction.InputAction;
import mezz.jei.gui.bookmarks.BookmarkList;
import mezz.jei.gui.bookmarks.IBookmark;
import mezz.jei.gui.bookmarks.IngredientBookmark;
import mezz.jei.gui.bookmarks.RecipeBookmark;
import mezz.jei.gui.overlay.elements.IElement;
import mezz.jei.gui.overlay.ingredients.IngredientGridTooltipHelper;
import mezz.jei.gui.overlay.bookmarks.BookmarkOverlay;
import mezz.jei.gui.overlay.ingredients.IngredientGridWithNavigation;
import mezz.jei.gui.overlay.ingredients.IngredientGrid;
import mezz.jei.gui.util.FocusUtil;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

public final class RecipeTreeFavorites {
    private static final long REFRESH_INTERVAL_NANOS = 200_000_000L;
    private static BookmarkList bookmarkList;
    private static List<IElement<?>> elements = List.of();
    private record GroupLayout(BookmarkGroup group, RecipeTreeNode root, PlannerAmount batches,
                               boolean rows, boolean collapsed, boolean linked, Set<String> collapsedRecipes) {
        GroupLayout(BookmarkGroup group) {
            this(group, group.tree.root(), group.tree.batches(), group.rows, group.collapsed,
                group.linked, Set.copyOf(group.collapsedRecipes));
        }
    }
    private record Layout(List<GroupLayout> groups, int columns, int bookmarks) {}
    private record BookmarkIndex(
        BookmarkList list,
        List<IElement<?>> source,
        long revision,
        Set<String> ingredientKeys,
        Set<String> allKeys,
        List<String> orderedAllKeys,
        Map<String, List<RecipeBookmark<?, ?>>> recipesByOutput
    ) {}
    private static Layout layout;
    private static BookmarkIndex bookmarkIndex;
    private static long lastRefreshNanos = Long.MIN_VALUE;
    private static int layoutNativeBookmarkCount = -1;
    private static int layoutBookmarkColumns = -1;
    private static boolean synchronizingNativeBookmarkLayout;
    private static final ITypedIngredient<ItemStack> ROW_BREAK_INGREDIENT = new ITypedIngredient<>() {
        @Override public IIngredientType<ItemStack> getType() { return VanillaTypes.ITEM_STACK; }
        @Override public ItemStack getIngredient() { return ItemStack.EMPTY; }
        @Override public ITypedIngredient<ItemStack> normalize(IIngredientHelper<ItemStack> helper) { return this; }
    };

    private RecipeTreeFavorites() {
    }

    public static void bind(BookmarkList list) {
        bookmarkList = list;
    }

    public static void clearRuntime() {
        NativeBookmarks.clearRuntime();
        com.y271727uy.advancedjei.feature.recipetree.ui.FavoriteRecipes.clearPanel();
        bookmarkList = null;
        bookmarkIndex = null;
        elements = List.of();
        layout = null;
        lastRefreshNanos = Long.MIN_VALUE;
        layoutNativeBookmarkCount = -1;
        layoutBookmarkColumns = -1;
        synchronizingNativeBookmarkLayout = false;
        CATEGORY_ICONS.clear();
    }

    private static void ensureBound() {
        if (bookmarkList != null) {
            return;
        }
        IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime != null && runtime.getBookmarkOverlay() instanceof BookmarkOverlay overlay) {
            bookmarkList = overlay.getBookmarkList();
        }
    }

    private static BookmarkIndex bookmarkIndex() {
        ensureBound();
        if (bookmarkList == null) {
            return null;
        }
        List<IElement<?>> source = NativeBookmarks.all(bookmarkList);
        long revision = NativeBookmarks.revision();
        BookmarkIndex cached = bookmarkIndex;
        if (cached != null
            && cached.list == bookmarkList
            && cached.source == source
            && cached.revision == revision) {
            return cached;
        }
        Set<String> ingredientKeys = new HashSet<>();
        Set<String> allKeys = new LinkedHashSet<>();
        Map<String, List<RecipeBookmark<?, ?>>> recipesByOutput = new HashMap<>();
        for (IElement<?> element : source) {
            IBookmark bookmark = element.getBookmark().orElse(null);
            if (bookmark == null) {
                continue;
            }
            boolean isIngredient = bookmark instanceof IngredientBookmark<?>;
            boolean isRecipe = !isIngredient && bookmark instanceof RecipeBookmark<?, ?>;
            if (!isIngredient && !isRecipe) {
                continue;
            }
            String key = typedIngredientKey(element.getTypedIngredient());
            if (key.isEmpty()) {
                continue;
            }
            allKeys.add(key);
            if (isIngredient) {
                ingredientKeys.add(key);
            } else {
                recipesByOutput.computeIfAbsent(key, ignored -> new ArrayList<>(2))
                    .add((RecipeBookmark<?, ?>) bookmark);
            }
        }
        BookmarkIndex built = new BookmarkIndex(
            bookmarkList,
            source,
            revision,
            Set.copyOf(ingredientKeys),
            Set.copyOf(allKeys),
            List.copyOf(allKeys),
            recipesByOutput
        );
        bookmarkIndex = built;
        return built;
    }

    public static Optional<RecipeRef> bookmarkedRecipe(
        ItemStack output,
        List<RecipeRef> candidates
    ) {
        if (output == null || output.isEmpty() || candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }
        BookmarkIndex index = bookmarkIndex();
        if (index == null || index.recipesByOutput.isEmpty()) {
            return Optional.empty();
        }
        String outputKey = IngredientKeys.ingredientKey(output);
        List<RecipeBookmark<?, ?>> bookmarks = index.recipesByOutput.get(outputKey);
        if (bookmarks == null || bookmarks.isEmpty()) {
            return Optional.empty();
        }
        for (RecipeBookmark<?, ?> bookmark : bookmarks) {
            Object category = bookmark.getRecipeCategory();
            Object recipe = bookmark.getRecipe();
            if (category == null || recipe == null) {
                continue;
            }
            for (RecipeRef candidate : candidates) {
                if (candidate.category() == category && Objects.equals(candidate.recipe(), recipe)) {
                    return Optional.of(candidate);
                }
            }
        }
        return Optional.empty();
    }

    public static Optional<ItemStack> bookmarkedCandidate(List<ItemStack> alternatives) {
        if (alternatives == null || alternatives.isEmpty()) {
            return Optional.empty();
        }
        BookmarkIndex index = bookmarkIndex();
        if (index == null || index.allKeys.isEmpty()) {
            return Optional.empty();
        }
        Map<String, ItemStack> matched = null;
        for (ItemStack alternative : alternatives) {
            if (alternative == null || alternative.isEmpty()) {
                continue;
            }
            String key = IngredientKeys.ingredientKey(alternative);
            if (index.allKeys.contains(key)) {
                if (matched == null) matched = new HashMap<>(4);
                matched.putIfAbsent(key, alternative);
            }
        }
        if (matched == null) {
            return Optional.empty();
        }
        if (matched.size() == 1) {
            return Optional.of(FluidRecipeIntegration.copyWithDisplay(matched.values().iterator().next()));
        }
        for (String bookmarkedKey : index.orderedAllKeys) {
            ItemStack candidate = matched.get(bookmarkedKey);
            if (candidate != null) {
                return Optional.of(FluidRecipeIntegration.copyWithDisplay(candidate));
            }
        }
        return Optional.empty();
    }

    public static Set<String> bookmarkedIngredientKeys() {
        BookmarkIndex index = bookmarkIndex();
        return index == null ? Set.of() : index.ingredientKeys;
    }

    private static String typedIngredientKey(ITypedIngredient<?> typed) {
        if (typed == null) {
            return "";
        }
        Optional<ItemStack> item = typed.getIngredient(VanillaTypes.ITEM_STACK);
        if (item.isPresent() && !item.get().isEmpty()) {
            return IngredientKeys.ingredientKey(item.get());
        }
        return FluidRecipeIntegration.fluid(typed)
            .map(value -> "fluid:" + net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(value.getFluid()))
            .orElse("");
    }

    public static List<IElement<?>> elements() {
        return Config.RECIPE_TREE_ENABLED.get() ? elements : List.of();
    }

    public static boolean isActive() {
        if (!Config.RECIPE_TREE_ENABLED.get()) return false;
        if (RecipeTreeSession.groups().isEmpty()) return false;
        if (elements.isEmpty()) refreshThrottled();
        return !elements.isEmpty();
    }

    public static BookmarkGroup groupOf(Object element) {
        return element instanceof SyntheticElement<?> synthetic ? synthetic.group : null;
    }

    public static boolean isChainEntry(Object element) {
        return element instanceof SyntheticElement<?>;
    }

    public static void refreshThrottled() {
        long now = System.nanoTime();
        long elapsed = now - lastRefreshNanos;
        if (lastRefreshNanos != Long.MIN_VALUE
            && elapsed >= 0L
            && elapsed < REFRESH_INTERVAL_NANOS) {
            return;
        }
        refreshNow();
    }

    public static void refreshBeforeBookmarkListNotification() {
        if (synchronizingNativeBookmarkLayout || bookmarkList == null || RecipeTreeSession.groups().isEmpty()) {
            return;
        }
        int columns = bookmarkColumns();
        int nativeBookmarks = nativeBookmarkCount();
        if (columns == layoutBookmarkColumns && nativeBookmarks == layoutNativeBookmarkCount) {
            return;
        }
        synchronizingNativeBookmarkLayout = true;
        try {
            refreshNow();
        } finally {
            synchronizingNativeBookmarkLayout = false;
        }
    }

    public static void refreshNow() {
        lastRefreshNanos = System.nanoTime();
        IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
        List<BookmarkGroup> groups = Config.RECIPE_TREE_ENABLED.get() && runtime != null
            ? RecipeTreeSession.groups() : List.of();
        int columns = bookmarkColumns();
        int nativeBookmarks = groups.isEmpty() ? 0 : nativeBookmarkCount();
        if (layoutMatches(layout, groups, columns, nativeBookmarks)) return;
        Layout nextLayout = new Layout(groups.stream().map(GroupLayout::new).toList(), columns, nativeBookmarks);
        List<IElement<?>> next = new ArrayList<>();
        for (BookmarkGroup group : groups) {
            appendTree(next, group, runtime, columns, nativeBookmarks + next.size());
        }
        boolean notify = !elements.isEmpty() || !next.isEmpty();
        boolean hasRowBreaks = false;
        for (IElement<?> item : next) {
            if (isRowBreak(item)) {
                hasRowBreaks = true;
                break;
            }
        }
        elements = wrapWithRowBreaks(next, hasRowBreaks);
        layoutNativeBookmarkCount = nativeBookmarks;
        layoutBookmarkColumns = columns;
        layout = nextLayout;
        if (notify && bookmarkList != null && !synchronizingNativeBookmarkLayout) {
            bookmarkList.notifyListenersOfChange();
        }
    }

    private static boolean layoutMatches(Layout current, List<BookmarkGroup> groups, int columns, int nativeBookmarks) {
        if (current == null || current.columns != columns || current.bookmarks != nativeBookmarks) {
            return false;
        }
        List<GroupLayout> cached = current.groups;
        if (cached.size() != groups.size()) {
            return false;
        }
        for (int i = 0, n = groups.size(); i < n; i++) {
            GroupLayout prev = cached.get(i);
            BookmarkGroup group = groups.get(i);
            if (prev.group != group
                || prev.root != group.tree.root()
                || !prev.batches.equals(group.tree.batches())
                || prev.rows != group.rows
                || prev.collapsed != group.collapsed
                || prev.linked != group.linked
                || !prev.collapsedRecipes.equals(group.collapsedRecipes)) {
                return false;
            }
        }
        return true;
    }

    private static void appendTree(List<IElement<?>> next, BookmarkGroup group, IJeiRuntime runtime,
                                   int columns, int cursor) {
        var tree = group.tree;
        List<IElement<?>> flat = new ArrayList<>();
        var steps = tree.craftingSteps();
        if (steps.isEmpty()) steps = tree.directTransferStep(tree.root()).stream().toList();
        for (var step : steps) {
            if (group.collapsed && !isRoot(group, step)) continue;
            var output = createTyped(runtime, step.stack());
            if (output.isEmpty()) continue;
            List<IElement<?>> line = new ArrayList<>();
            line.add(new SyntheticElement<>(group, output.get(), step, null, tree.outputPerCraft(step)));
            if (canFold(group) && !group.collapsedRecipes.contains(step.recipe().key())) {
                for (var input : tree.chainInputs(step, group.linked)) {
                    if (columns > 1 && group.rows && line.size() % columns == 0) line.add(createRowBreak());
                    addMaterial(line, group, runtime, input);
                }
            }
            if (group.rows) cursor = appendGroup(next, line, columns, cursor);
            else flat.addAll(line);
        }
        if (!group.rows && group.linked && !group.collapsed) {
            for (var input : tree.analyze().costs()) addMaterial(flat, group, runtime, input);
        }
        appendGroup(next, flat, columns, cursor);
    }

    private static boolean isRoot(BookmarkGroup group, CraftStep step) {
        var root = group.tree.root().recipe();
        return root != null && root.ref().key().equals(step.recipe().key());
    }

    private static boolean canFold(BookmarkGroup group) {
        return !group.collapsed && (group.rows || !group.linked);
    }

    private static void addMaterial(List<IElement<?>> line, BookmarkGroup group, IJeiRuntime runtime,
                                    Cost input) {
        createTyped(runtime, input.stack()).ifPresent(typed ->
            line.add(new SyntheticElement<>(group, typed, null, input, 0)));
    }

    private static int appendGroup(List<IElement<?>> destination, List<IElement<?>> group, int columns, int currentCount) {
        if (group.isEmpty()) {
            return currentCount;
        }
        int padding = (columns - (currentCount % columns)) % columns;
        for (int i = 0; i < padding; i++) {
            destination.add(createRowBreak());
        }
        destination.addAll(group);
        int remainder = group.size() % columns;
        if (remainder != 0) {
            for (int i = remainder; i < columns; i++) {
                destination.add(createRowBreak());
            }
        }
        return currentCount + padding + group.size() + ((columns - remainder) % columns);
    }

    private static int nativeBookmarkCount() {
        return bookmarkList == null ? 0 : NativeBookmarks.projectedCount(bookmarkList);
    }

    public static int bookmarkColumns() {
        int laidOut = laidOutBookmarkColumns();
        if (laidOut > 0) return laidOut;
        return Internal.getOptionalClientConfigs()
            .map(configs -> Math.max(1, configs.getBookmarkListConfig().getMaxColumns()))
            .orElse(9);
    }

    private static int laidOutBookmarkColumns() {
        IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime == null || !(runtime.getBookmarkOverlay() instanceof BookmarkOverlay overlay)) return -1;
        Object value = JeiReflectionIntegration.readField(overlay, "contents");
        if (!(value instanceof IngredientGridWithNavigation contents)) return -1;
        Object grid = JeiReflectionIntegration.readField(contents, "ingredientGrid");
        return grid instanceof IngredientGrid ingredients ? ingredients.getColumnCount() : -1;
    }

    public static IElement<?> createRowBreak() { return RowBreakElement.INSTANCE; }

    public static boolean isRowBreak(Object element) { return element instanceof RowBreakElement; }

    public static List<IElement<?>> wrapWithRowBreaks(List<IElement<?>> list, boolean hasRowBreaks) {
        List<IElement<?>> immutable = List.copyOf(list);
        return hasRowBreaks ? new RowBreakList(immutable) : immutable;
    }

    public static boolean containsRowBreaks(List<IElement<?>> list) {
        return list instanceof RowBreakList;
    }

    private static final class RowBreakList extends java.util.AbstractList<IElement<?>> implements java.util.RandomAccess {
        private final List<IElement<?>> delegate;

        private RowBreakList(List<IElement<?>> delegate) {
            this.delegate = delegate;
        }

        @Override
        public IElement<?> get(int index) {
            return delegate.get(index);
        }

        @Override
        public int size() {
            return delegate.size();
        }
    }

    private enum RowBreakElement implements IElement<ItemStack> {
        INSTANCE;
        @Override public ITypedIngredient<ItemStack> getTypedIngredient() { return ROW_BREAK_INGREDIENT; }
        @Override public Optional<IBookmark> getBookmark() { return Optional.empty(); }
        @Override public IDrawable createRenderOverlay() { return null; }
        @Override public void show(IRecipesGui recipesGui, FocusUtil focusUtil, List<RecipeIngredientRole> roles) { }
        @Override public void getTooltip(JeiTooltip tooltip, IngredientGridTooltipHelper tooltipHelper,
                                         IIngredientRenderer<ItemStack> renderer, IIngredientHelper<ItemStack> helper) { }
        @Override public boolean isVisible() { return false; }
        @Override public void tick() { }
    }

    private static Optional<ITypedIngredient<?>> createTyped(IJeiRuntime runtime, ItemStack source) {
        ItemStack stack = FluidRecipeIntegration.copyWithDisplay(source);
        stack.setCount(1);
        return FluidRecipeIntegration.toTyped(runtime.getIngredientManager(), stack);
    }

    public static String amount(PlannerAmount value) {
        return value.fitsLong() ? amount(value.longValue()) : TreeAmounts.compact(value);
    }

    public static String amount(long value) {
        if (value >= 1_000_000_000L) return String.format(java.util.Locale.ROOT, "%.1fB", value / 1_000_000_000.0).replace(".0", "");
        if (value >= 1_000_000L) return String.format(java.util.Locale.ROOT, "%.1fM", value / 1_000_000.0).replace(".0", "");
        if (value >= 10_000L) return String.format(java.util.Locale.ROOT, "%.1fK", value / 1_000.0).replace(".0", "");
        return Long.toString(value);
    }

    private static final class SyntheticElement<T> implements IElement<T> {
        private final BookmarkGroup group;
        private final ITypedIngredient<T> typed;
        private final CraftStep step;
        private final Cost cost;
        private final long outputPerCraft;

        private SyntheticElement(
            BookmarkGroup group,
            ITypedIngredient<T> typed,
            CraftStep step,
            Cost cost,
            long outputPerCraft
        ) {
            this.group = group;
            this.typed = typed;
            this.step = step;
            this.cost = cost;
            this.outputPerCraft = outputPerCraft;
        }

        @Override public ITypedIngredient<T> getTypedIngredient() { return typed; }
        @Override public Optional<IBookmark> getBookmark() { return Optional.empty(); }
        @Override public boolean isVisible() { return true; }
        @Override public void tick() { }

        @Override
        public IDrawable createRenderOverlay() {
            return new AmountOverlay(quantityText(total()), 0xFFFFFFFF,
                step == null ? null : categoryIcon(step.recipe().category()));
        }

        @Override
        @SuppressWarnings({"rawtypes", "unchecked"})
        public void show(IRecipesGui recipesGui, FocusUtil focusUtil, List<RecipeIngredientRole> roles) {
            if (step != null) {
                IRecipeCategory category = step.recipe().category();
                if (!roles.isEmpty() && !roles.contains(RecipeIngredientRole.OUTPUT)) {
                    recipesGui.show(focusUtil.createFocuses(typed, roles));
                    return;
                }
                List<IFocus<?>> focuses = focusUtil.createFocuses(
                    typed,
                    List.of(RecipeIngredientRole.OUTPUT)
                );
                IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
                if (runtime == null) {
                    recipesGui.showRecipes(category, List.of(step.recipe().recipe()), focuses);
                    return;
                }
                RecipeBookmarkNavigationContext.showInCategoryFirst(
                    category,
                    () -> recipesGui.show(focuses)
                );
                return;
            }
            recipesGui.show(focusUtil.createFocuses(typed, roles));
        }

        private boolean craftEnabled() {
            return step != null && group.linked && Config.AUTOMATIC_CRAFTING_ENABLED.get()
                && Config.RECIPE_TREE_ENABLED.get() && !Internal.getClientToggleState().isCheatItemsEnabled();
        }

        @Override
        public Optional<InputAction> prepareAction(UserInput input, IInternalKeyMappings keys) {
            if (step == null) return Optional.empty();
            if (input.isKeyboardInput() && AdvancedKeys.typing(Minecraft.getInstance().screen)) return Optional.empty();
            String key = step.recipe().key();
            if (AdvancedKeys.FOLD.pressed(input.getKey()) && canFold(group)) {
                return action(() -> {
                    if (!group.collapsedRecipes.add(key)) group.collapsedRecipes.remove(key);
                    RecipeTreeSession.groupChanged(group);
                });
            }
            if (AdvancedKeys.REMOVE.pressed(input.getKey()) && !isRoot(group, step)) {
                return action(() -> {
                    if (!isRoot(group, step) && group.tree.removeGroupRecipe(key)) {
                        group.collapsedRecipes.remove(key);
                        RecipeTreeSession.groupChanged(group);
                    }
                });
            }
            if (!AdvancedKeys.CRAFT.pressed(input.getKey()) || !craftEnabled()) return Optional.empty();
            return action(() -> {
                if (!craftEnabled()) return;
                RecipeTreeSession.selectGroup(group);
                if (RecipeTreeSession.craftingTree() != group.tree) return;
                if (!RecipeTreeTransfer.transfer(step, true)) {
                    var player = Minecraft.getInstance().player;
                    if (player != null) player.displayClientMessage(RecipeTreeTransfer.failureMessage(), true);
                }
            });
        }

        private Optional<InputAction> action(Runnable run) {
            return Optional.of(new InputAction(release -> {
                if (!release.isSimulate()) run.run();
            }).when(() -> isActive() && elements.contains(this) && RecipeTreeSession.groups().contains(group))
                .within((x, y) -> {
                    var runtime = DirectoryRecipePlugin.getJeiRuntime();
                    return runtime != null && runtime.getBookmarkOverlay() instanceof BookmarkOverlay overlay
                        && overlay.isListDisplayed() && overlay.getIngredientUnderMouse(x, y)
                            .anyMatch(click -> click.getElement() == this);
                }));
        }

        @Override
        public void getTooltip(JeiTooltip tooltip, IngredientGridTooltipHelper tooltipHelper,
                               IIngredientRenderer<T> renderer, IIngredientHelper<T> helper) {
            tooltipHelper.getIngredientTooltip(tooltip, typed, renderer, helper);
            FluidRecipeIntegration.fluid(typed).ifPresent(value -> tooltip.add(
                Component.translatable(
                    "advancedjei.recipe_tree.favorite.fluid_amount",
                    FluidRecipeIntegration.formatAmount(value.getAmount())
                ).withStyle(ChatFormatting.GRAY)
            ));
            JeiTooltipIntegration.addAlternatives(tooltip, DirectoryRecipePlugin.getJeiRuntime(), tooltipAlternatives());
            long owned = owned();
            PlannerAmount total = total();
            ItemStack source = sourceStack();
            if (!source.isEmpty() && FluidRecipeIntegration.fluidKey(source).isPresent()) {
                PlannerAmount requiredAmount = FluidRecipeIntegration.amountForUnits(source, total);
                PlannerAmount remainingAmount = requiredAmount.subtract(owned).max(PlannerAmount.ZERO);
                tooltip.add(Component.translatable(
                    "advancedjei.recipe_tree.favorite.remaining",
                    FluidRecipeIntegration.formatAmount(remainingAmount)
                ).withStyle(ChatFormatting.GRAY));
                tooltip.add(Component.translatable(
                    "advancedjei.recipe_tree.favorite.obtained",
                    FluidRecipeIntegration.formatAmount(owned),
                    FluidRecipeIntegration.formatAmount(requiredAmount)
                ).withStyle(ChatFormatting.GRAY));
            } else {
                PlannerAmount remaining = total.subtract(owned).max(PlannerAmount.ZERO);
                tooltip.add(Component.translatable("advancedjei.recipe_tree.favorite.remaining", quantityText(remaining)).withStyle(ChatFormatting.GRAY));
                tooltip.add(Component.translatable("advancedjei.recipe_tree.favorite.obtained", amount(owned), quantityText(total)).withStyle(ChatFormatting.GRAY));
            }
            if (step != null && canFold(group)) {
                tooltip.add(Component.translatable("advancedjei.chain.recipe_fold", AdvancedKeys.FOLD.getTranslatedKeyMessage()).withStyle(ChatFormatting.GRAY));
            }
            if (step != null && !isRoot(group, step)) {
                tooltip.add(Component.translatable("advancedjei.chain.recipe_remove", AdvancedKeys.REMOVE.getTranslatedKeyMessage()).withStyle(ChatFormatting.GRAY));
            }
            if (step != null && group.linked && Config.AUTOMATIC_CRAFTING_ENABLED.get()) {
                tooltip.add(Component.translatable(craftEnabled()
                    ? "advancedjei.recipe_tree.favorite.control_click"
                    : "advancedjei.recipe_tree.favorite.close_cheat_mode", AdvancedKeys.CRAFT.getTranslatedKeyMessage()).withStyle(ChatFormatting.WHITE));
            }
        }

        private List<ItemStack> tooltipAlternatives() {
            return step == null
                ? (cost == null ? List.of() : cost.alternatives())
                : step.alternatives();
        }

        private String quantityText(PlannerAmount units) {
            ItemStack source = sourceStack();
            if (!source.isEmpty() && FluidRecipeIntegration.fluidKey(source).isPresent()) {
                return FluidRecipeIntegration.formatAmount(FluidRecipeIntegration.amountForUnits(source, units));
            }
            return amount(units);
        }

        private ItemStack sourceStack() {
            return step == null
                ? (cost == null ? ItemStack.EMPTY : cost.stack())
                : step.stack();
        }

        private long owned() {
            return step == null
                ? TreeInventory.inventoryAmount(cost.alternatives())
                : TreeInventory.inventoryAmount(step.alternatives());
        }

        private PlannerAmount total() {
            return step == null ? cost.required() : group.linked ? step.total() : PlannerAmount.of(outputPerCraft);
        }

    }

    private static final java.util.Map<IRecipeCategory<?>, IDrawable> CATEGORY_ICONS = new java.util.WeakHashMap<>();

    public static IDrawable categoryIcon(IRecipeCategory<?> category) {
        IDrawable icon = category.getIcon();
        if (icon != null) return icon;
        icon = CATEGORY_ICONS.get(category);
        if (icon != null) return icon;
        IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime == null) return null;
        try {
            icon = runtime.getRecipeManager().createRecipeCatalystLookup(category.getRecipeType()).get()
                .findFirst().map(runtime.getJeiHelpers().getGuiHelper()::createDrawableIngredient).orElse(null);
            if (icon != null) CATEGORY_ICONS.put(category, icon);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
        return icon;
    }

    public record AmountOverlay(String value, int color, IDrawable categoryIcon) implements IDrawable {
        @Override public int getWidth() { return 16; }
        @Override public int getHeight() { return 16; }

        @Override
        public void draw(GuiGraphics graphics, int xOffset, int yOffset) {
            draw(graphics, value, color, categoryIcon, xOffset, yOffset);
        }

        public static void draw(GuiGraphics graphics, String value, int color, IDrawable categoryIcon,
                                int xOffset, int yOffset) {
            var font = Minecraft.getInstance().font;
            int textWidth = Math.max(1, font.width(value));
            float scale = Math.min(1.0f, 16.0f / textWidth);
            graphics.pose().pushPose();
            if (categoryIcon != null && categoryIcon.getWidth() > 0 && categoryIcon.getHeight() > 0) {
                graphics.pose().pushPose();
                // Match the depth and Z scale of JEI's native recipe bookmark icon.
                graphics.pose().translate(xOffset + 8, yOffset + 8, 200);
                float iconScale = Math.min(8.0f / categoryIcon.getWidth(), 8.0f / categoryIcon.getHeight());
                graphics.pose().scale(iconScale, iconScale, 0.5f);
                categoryIcon.draw(graphics, 0, 0);
                graphics.pose().popPose();
            }
            graphics.pose().translate(0, 0, 300);
            graphics.pose().translate(xOffset + 17, yOffset + (categoryIcon == null ? 9 : 0), 0);
            graphics.pose().scale(scale, scale, 1.0f);
            graphics.drawString(font, value, -textWidth, 0, color, true);
            graphics.pose().popPose();
        }
    }
}
