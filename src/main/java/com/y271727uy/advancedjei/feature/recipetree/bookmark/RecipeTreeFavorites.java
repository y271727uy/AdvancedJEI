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

    public static Optional<RecipeRef> bookmarkedRecipe(ItemStack product, List<RecipeRef> options) {
        if (product == null || product.isEmpty() || options == null || options.isEmpty()) return Optional.empty();
        var saved = bookmarkIndex();
        if (saved == null) return Optional.empty();
        var links = saved.recipesByOutput.get(IngredientKeys.ingredientKey(product));
        if (links == null) return Optional.empty();
        return links.stream().flatMap(link -> {
            var type = link.getRecipeCategory();
            var value = link.getRecipe();
            return options.stream().filter(option -> type != null && value != null
                && type == option.category() && Objects.equals(option.recipe(), value));
        }).findFirst();
    }

    public static Optional<ItemStack> bookmarkedCandidate(List<ItemStack> options) {
        if (options == null || options.isEmpty()) return Optional.empty();
        var saved = bookmarkIndex();
        if (saved == null || saved.allKeys.isEmpty()) return Optional.empty();
        var choices = new HashMap<String, ItemStack>();
        for (var item : options) {
            if (item == null || item.isEmpty()) continue;
            String id = IngredientKeys.ingredientKey(item);
            if (saved.allKeys.contains(id)) choices.putIfAbsent(id, item);
        }
        if (choices.isEmpty()) return Optional.empty();
        var first = choices.size() == 1 ? choices.values().stream().findFirst()
            : saved.orderedAllKeys.stream().map(choices::get).filter(Objects::nonNull).findFirst();
        return first.map(FluidRecipeIntegration::copyWithDisplay);
    }

    public static Set<String> bookmarkedIngredientKeys() {
        BookmarkIndex index = bookmarkIndex();
        return index == null ? Set.of() : index.ingredientKeys;
    }

    private static String typedIngredientKey(ITypedIngredient<?> entry) {
        if (entry == null) return "";
        return entry.getIngredient(VanillaTypes.ITEM_STACK).filter(item -> !item.isEmpty())
            .map(IngredientKeys::ingredientKey)
            .or(() -> FluidRecipeIntegration.fluid(entry).map(FluidRecipeIntegration::fluidKey)).orElse("");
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
        long age = System.nanoTime() - lastRefreshNanos;
        if (lastRefreshNanos == Long.MIN_VALUE || age < 0 || age >= REFRESH_INTERVAL_NANOS) refreshNow();
    }

    public static void refreshBeforeBookmarkListNotification() {
        if (bookmarkList == null || synchronizingNativeBookmarkLayout) return;
        if (RecipeTreeSession.groups().isEmpty()) return;
        if (layoutBookmarkColumns == bookmarkColumns() && layoutNativeBookmarkCount == nativeBookmarkCount()) return;
        synchronizingNativeBookmarkLayout = true;
        try {
            refreshNow();
        } finally {
            synchronizingNativeBookmarkLayout = false;
        }
    }

    public static void refreshNow() {
        lastRefreshNanos = System.nanoTime();
        var jei = DirectoryRecipePlugin.getJeiRuntime();
        List<BookmarkGroup> active = jei != null && Config.RECIPE_TREE_ENABLED.get() ? RecipeTreeSession.groups() : List.of();
        int width = bookmarkColumns();
        int prefix = active.isEmpty() ? 0 : nativeBookmarkCount();
        if (layoutMatches(layout, active, width, prefix)) return;
        var snapshot = new Layout(active.stream().map(GroupLayout::new).toList(), width, prefix);
        var rows = new ArrayList<IElement<?>>();
        active.forEach(group -> appendTree(rows, group, jei, width, prefix + rows.size()));
        boolean changed = !(rows.isEmpty() && elements.isEmpty());
        elements = wrapWithRowBreaks(rows, rows.stream().anyMatch(RecipeTreeFavorites::isRowBreak));
        layoutBookmarkColumns = width;
        layoutNativeBookmarkCount = prefix;
        layout = snapshot;
        if (changed && !synchronizingNativeBookmarkLayout && bookmarkList != null) bookmarkList.notifyListenersOfChange();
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

    private static int appendGroup(List<IElement<?>> rows, List<IElement<?>> entries, int width, int offset) {
        if (entries.isEmpty()) return offset;
        int previous = rows.size();
        pad(rows, offset, width);
        rows.addAll(entries);
        pad(rows, entries.size(), width);
        return offset + (rows.size() - previous);
    }

    private static void pad(List<IElement<?>> rows, int occupied, int width) {
        int free = Math.floorMod(-occupied, width);
        while (free-- > 0) rows.add(createRowBreak());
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
        public void show(IRecipesGui gui, FocusUtil helper, List<RecipeIngredientRole> roles) {
            boolean output = roles.isEmpty() || roles.contains(RecipeIngredientRole.OUTPUT);
            if (step == null || !output) {
                gui.show(helper.createFocuses(typed, roles));
                return;
            }
            var ref = step.recipe();
            var targets = helper.createFocuses(typed, List.of(RecipeIngredientRole.OUTPUT));
            if (DirectoryRecipePlugin.getJeiRuntime() != null) {
                RecipeBookmarkNavigationContext.showInCategoryFirst(ref.category(), () -> gui.show(targets));
            } else {
                gui.showRecipes((IRecipeCategory) ref.category(), List.of(ref.recipe()), targets);
            }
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
            if (step != null) FluidRecipeIntegration.fluid(typed).ifPresent(fluid ->
                hint(tooltip, "fluid_amount", FluidRecipeIntegration.formatAmount(fluid.getAmount())));
            JeiTooltipIntegration.addAlternatives(tooltip, DirectoryRecipePlugin.getJeiRuntime(), tooltipAlternatives());
            var source = sourceStack();
            boolean liquid = FluidRecipeIntegration.fluidKey(source).isPresent();
            long have = owned();
            var need = liquid ? FluidRecipeIntegration.amountForUnits(source, total()) : total();
            var left = need.subtract(have).max(PlannerAmount.ZERO);
            hint(tooltip, "remaining", liquid ? FluidRecipeIntegration.formatAmount(left) : amount(left));
            hint(tooltip, "obtained", liquid ? FluidRecipeIntegration.formatAmount(have) : amount(have),
                liquid ? FluidRecipeIntegration.formatAmount(need) : amount(need));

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

        private void hint(JeiTooltip tooltip, String key, Object... args) {
            var line = Component.translatable("advancedjei.recipe_tree.favorite." + key, args);
            tooltip.add(line.withStyle(ChatFormatting.GRAY));
        }

        private List<ItemStack> tooltipAlternatives() {
            if (step != null) return step.alternatives();
            return cost == null ? List.of() : cost.alternatives();
        }

        private String quantityText(PlannerAmount units) {
            var item = sourceStack();
            return FluidRecipeIntegration.fluidKey(item).isEmpty() ? amount(units)
                : FluidRecipeIntegration.formatAmount(FluidRecipeIntegration.amountForUnits(item, units));
        }

        private ItemStack sourceStack() {
            if (step != null) return step.stack();
            return cost == null ? ItemStack.EMPTY : cost.stack();
        }

        private long owned() {
            return TreeInventory.inventoryAmount(tooltipAlternatives());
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

        public static void draw(GuiGraphics gui, String label, int tint, IDrawable icon, int x, int y) {
            var pose = gui.pose();
            if (icon != null && Math.min(icon.getWidth(), icon.getHeight()) > 0) {
                float factor = 8f / Math.max(icon.getWidth(), icon.getHeight());
                pose.pushPose();
                pose.translate(x + 8, y + 8, 200);
                pose.scale(factor, factor, .5f);
                icon.draw(gui, 0, 0);
                pose.popPose();
            }
            var font = Minecraft.getInstance().font;
            int width = Math.max(font.width(label), 1);
            float ratio = 16f / Math.max(16, width);
            pose.pushPose();
            pose.translate(x + 17, icon == null ? y + 9 : y, 300);
            pose.scale(ratio, ratio, 1);
            gui.drawString(font, label, -width, 0, tint, true);
            pose.popPose();
        }
    }
}
