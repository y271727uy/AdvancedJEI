package com.y271727uy.advancedjei.feature.recipetree.core.lookup;

import com.y271727uy.advancedjei.feature.recipetree.core.supply.CandidateSupply;
import com.y271727uy.advancedjei.feature.recipetree.core.model.CycleMaterial;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeInput;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeRef;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.TreeInventory;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTreeExpander;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import com.y271727uy.advancedjei.config.Config;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class RecipeLookup {
    private RecipeLookup() {
    }

    private static final Map<String, List<RecipeRef>> CANDIDATE_CACHE = new HashMap<>();
    private static final Map<String, List<RecipeSnapshot>> SNAPSHOT_CACHE = new HashMap<>();

    private static final int MAX_CACHED_LAYOUTS = 128;
    private static final Map<RecipeRef, RecipeSnapshot> RECIPE_SNAPSHOT_CACHE = new HashMap<>();
    private static final Map<RecipeRef, IRecipeLayoutDrawable<?>> LAYOUT_CACHE =
        new LinkedHashMap<>(MAX_CACHED_LAYOUTS, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<RecipeRef, IRecipeLayoutDrawable<?>> eldest) {
                return size() > MAX_CACHED_LAYOUTS;
            }
        };

    private static boolean eligible(IRecipeLayoutDrawable<?> view) {
        return view != null && isSupportedCategory(view.getRecipeCategory());
    }

    public static boolean isSupported(IRecipeLayoutDrawable<?> layout) {
        if (!eligible(layout)) return false;
        return layout.getRecipeSlotsView().getSlotViews().stream()
            .filter(view -> view.getRole() == RecipeIngredientRole.OUTPUT)
            .flatMap(IRecipeSlotView::getAllIngredients)
            .anyMatch(RecipeLookup::usable);
    }

    private static boolean usable(ITypedIngredient<?> entry) {
        if (entry == null) return false;
        if (entry.getItemStack().filter(item -> !item.isEmpty()).isPresent()) return true;
        if (entry.getIngredient(VanillaTypes.ITEM_STACK).filter(item -> !item.isEmpty()).isPresent()) return true;
        return FluidRecipeIntegration.fluid(entry).filter(value -> !value.isEmpty()).isPresent();
    }

    public static boolean isSupportedCategory(IRecipeCategory<?> category) {
        if (category == null) return false;
        var id = category.getRecipeType().getUid();
        return !id.getPath().startsWith("tag_recipes/") && !Config.isRecipeTypeDisabled(id);
    }

    public static Optional<ItemStack> firstOutput(IRecipeLayoutDrawable<?> layout) {
        if (!eligible(layout)) return Optional.empty();
        for (var view : layout.getRecipeSlotsView().getSlotViews()) {
            if (view.getRole() != RecipeIngredientRole.OUTPUT) continue;
            for (var product : displayedStacks(view, false)) {
                if (!product.isEmpty()) return Optional.of(TreeStacks.copyStack(product));
            }
        }
        return Optional.empty();
    }

    public static RecipeRef recipeRef(IRecipeLayoutDrawable<?> layout) {
        return ref(layout.getRecipeCategory(), layout.getRecipe());
    }

    public static Optional<RecipeSnapshot> snapshot(IRecipeLayoutDrawable<?> view) {
        if (!eligible(view)) return Optional.empty();
        var key = recipeRef(view);
        if (!RECIPE_SNAPSHOT_CACHE.containsKey(key) && !isSupported(view)) return Optional.empty();
        return Optional.ofNullable(snapshot(key));
    }

    public static RecipeSnapshot snapshot(RecipeRef key) {
        if (key == null) return null;
        var existing = RECIPE_SNAPSHOT_CACHE.get(key);
        if (existing != null) return existing;
        return layout(key, false).map(view -> snapshot(key, view)).orElse(null);
    }

    public static Optional<IRecipeLayoutDrawable<?>> createLayout(RecipeRef ref) {
        return layout(ref, true);
    }

    // Snapshot-only reads may reuse a live layout but should not evict visible recipes.
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Optional<IRecipeLayoutDrawable<?>> layout(RecipeRef key, boolean retain) {
        if (key == null || !isSupportedCategory(key.category())) return Optional.empty();
        var existing = LAYOUT_CACHE.get(key);
        if (existing != null) return Optional.of(existing);
        var jei = DirectoryRecipePlugin.getJeiRuntime();
        if (jei == null || mezz.jei.common.Internal.getOptionalJeiRuntime().isEmpty()) return Optional.empty();
        var focus = jei.getJeiHelpers().getFocusFactory().getEmptyFocusGroup();
        Optional<IRecipeLayoutDrawable<?>> created = (Optional) jei.getRecipeManager()
            .createRecipeLayoutDrawable((IRecipeCategory) key.category(), key.recipe(), focus);
        if (retain) created.ifPresent(view -> LAYOUT_CACHE.put(key, view));
        return created;
    }

    private record Preview(Query query, List<Runnable> listeners) {}
    private static final Map<String, Preview> previews = new LinkedHashMap<>();

    /** UI callers can show a placeholder until the complete list is available. */
    public static List<RecipeRef> preview(ItemStack target, Runnable onReady) {
        if (target == null || target.isEmpty()) return List.of();
        String id = IngredientKeys.ingredientKey(target);
        var known = CANDIDATE_CACHE.get(id);
        if (known != null) return known;
        var pending = previews.computeIfAbsent(id,
            ignored -> new Preview(new Query(TreeStacks.copyStack(target)), new ArrayList<>()));
        if (onReady != null) pending.listeners.add(onReady);
        return null;
    }

    public static void advancePreviews() {
        if (previews.isEmpty() || DirectoryRecipePlugin.getJeiRuntime() == null) return;
        Map.Entry<String, Preview> entry = null;
        for (var candidate : previews.entrySet()) {
            if (!candidate.getValue().listeners.isEmpty()) {
                entry = candidate;
                break;
            }
            if (entry == null) entry = candidate;
        }
        var pending = entry.getValue();
        var choices = pending.query.advance(System.nanoTime() + 400_000L);
        if (choices == null) return;
        if (!previews.remove(entry.getKey(), pending)) return;
        CANDIDATE_CACHE.putIfAbsent(entry.getKey(), choices);
        pending.listeners.forEach(Runnable::run);
    }

    public static List<RecipeRef> candidates(ItemStack target) {
        return new Query(target).advance(Long.MAX_VALUE);
    }

    /** Consume the two JEI streams separately: flatMap can drain a whole category in hasNext().
     * Only the client thread touches these iterators. A partial result is never cached. */
    public static final class Query {
        private final ItemStack target;
        private String id;
        private IJeiRuntime runtime;
        private List<IFocus<?>> focus;
        private java.util.stream.Stream<? extends IRecipeCategory<?>> categories;
        private java.util.Iterator<? extends IRecipeCategory<?>> types;
        private IRecipeCategory<?> category;
        private java.util.stream.Stream<?> recipes;
        private java.util.Iterator<?> values;
        private final List<RecipeRef> found = new ArrayList<>();
        private List<RecipeRef> result;

        public Query(ItemStack target) {
            this.target = target;
        }

        public List<RecipeRef> advance(long deadline) {
            if (result != null) return result;
            var jei = DirectoryRecipePlugin.getJeiRuntime();
            if (jei == null || target == null || target.isEmpty()) return List.of();
            if (id == null) id = IngredientKeys.ingredientKey(target);
            var cached = CANDIDATE_CACHE.get(id);
            if (cached != null) {
                close();
                return result = cached;
            }
            if (runtime != null && runtime != jei) {
                close();
                found.clear();
            }
            if (categories == null) {
                runtime = jei;
                IFocus<?> filter = FluidRecipeIntegration.createOutputFocus(jei, target).orElse(null);
                if (filter == null) filter = createOutputFocus(jei, target).orElse(null);
                if (filter == null) return result = List.of();
                focus = List.of(filter);
                categories = jei.getRecipeManager().createRecipeCategoryLookup().limitFocus(focus).get();
                types = categories.iterator();
            }
            int batch = 0;
            while (true) {
                if (deadline != Long.MAX_VALUE && (batch++ & 15) == 0 && System.nanoTime() >= deadline) return null;
                if (values != null) {
                    if (values.hasNext()) found.add(ref(category, values.next()));
                    else {
                        recipes.close();
                        recipes = null;
                        values = null;
                        batch = 0;
                    }
                } else if (types.hasNext()) {
                    category = types.next();
                    if (!isSupportedCategory(category)) continue;
                    recipes = jei.getRecipeManager().createRecipeLookup(category.getRecipeType()).limitFocus(focus).get();
                    values = recipes.iterator();
                    batch = 0;
                } else {
                    close();
                    result = List.copyOf(found);
                    CANDIDATE_CACHE.put(id, result);
                    return result;
                }
            }
        }

        private void close() {
            if (recipes != null) recipes.close();
            if (categories != null) categories.close();
            categories = null;
            recipes = null;
            values = null;
        }
    }

    public static Optional<IFocus<ItemStack>> createOutputFocus(IJeiRuntime jei, ItemStack item) {
        if (jei == null || item == null || item.isEmpty()) return Optional.empty();
        try {
            var factory = jei.getJeiHelpers().getFocusFactory();
            var focus = factory.createFocus(RecipeIngredientRole.OUTPUT, VanillaTypes.ITEM_STACK, item.copyWithCount(1));
            return Optional.of(focus);
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    public static List<RecipeSnapshot> candidateSnapshots(ItemStack target) {
        String id = IngredientKeys.ingredientKey(target);
        var known = SNAPSHOT_CACHE.get(id);
        if (known != null) return known;
        var matches = new ArrayList<RecipeSnapshot>();
        for (var key : candidates(target)) {
            var data = snapshot(key);
            if (data != null && data.produces(id)) matches.add(data);
        }
        var result = List.copyOf(matches);
        SNAPSHOT_CACHE.put(id, result);
        return result;
    }

    public static void clearCaches() {
        previews.values().forEach(pending -> pending.query.close());
        previews.clear();
        CANDIDATE_CACHE.clear();
        SNAPSHOT_CACHE.clear();
        RECIPE_SNAPSHOT_CACHE.clear();
        LAYOUT_CACHE.clear();
        RecipeTreeExpander.clearCaches();
        IngredientKeys.clear();
        FluidRecipeIntegration.clear();
        CandidateSupply.clear();
        TreeInventory.clear();
    }

    private static List<CycleMaterial> cycleMaterials(
        List<? extends ITypedIngredient<?>> ingredients,
        boolean input,
        String[] unsupportedReason
    ) {
        Map<String, CycleMaterial> materials = new LinkedHashMap<>();
        for (ITypedIngredient<?> ingredient : ingredients) {
            if (ingredient == null) continue;
            Optional<net.minecraftforge.fluids.FluidStack> fluid = FluidRecipeIntegration.fluid(ingredient);
            if (fluid.isPresent()) {
                var value = fluid.get();
                String key = FluidRecipeIntegration.fluidKey(value);
                if (!key.isEmpty() && value.getAmount() > 0) {
                    materials.putIfAbsent(key + "=" + value.getAmount(), new CycleMaterial(key, value.getAmount()));
                    continue;
                }
            }
            Optional<ItemStack> item = ingredient.getItemStack()
                .or(() -> ingredient.getIngredient(VanillaTypes.ITEM_STACK))
                .filter(stack -> !stack.isEmpty());
            if (item.isEmpty()) {
                if (unsupportedReason[0].isEmpty()) unsupportedReason[0] = "Ingredient is not a stable item or fluid";
                continue;
            }
            ItemStack stack = item.get();
            if (input && (stack.isDamageableItem() || stack.hasCraftingRemainingItem())
                && unsupportedReason[0].isEmpty()) {
                unsupportedReason[0] = "Input durability or remainder is not represented";
            }
            String key = IngredientKeys.ingredientKey(stack);
            long amount = stack.getCount();
            materials.putIfAbsent(key + "=" + amount, new CycleMaterial(key, amount));
        }
        if (materials.isEmpty() && !ingredients.isEmpty() && unsupportedReason[0].isEmpty()) {
            unsupportedReason[0] = "Ingredient alternatives could not be normalized";
        }
        return List.copyOf(materials.values());
    }

    static RecipeSnapshot snapshot(RecipeRef ref, IRecipeLayoutDrawable<?> layout) {
        RecipeSnapshot cached = RECIPE_SNAPSHOT_CACHE.get(ref);
        if (cached != null) {
            return cached;
        }
        Map<String, MutableRecipeInput> groupedInputs = new LinkedHashMap<>();
        Map<String, ItemStack> outputs = new LinkedHashMap<>();
        List<List<ItemStack>> outputSlots = new ArrayList<>();
        // JEI does not certify deterministic outputs or container returns for custom machines.
        Class<?> type = ref.recipe().getClass();
        boolean fixed = type == net.minecraft.world.item.crafting.ShapedRecipe.class
            || type == net.minecraft.world.item.crafting.ShapelessRecipe.class
            || type == net.minecraft.world.item.crafting.StonecutterRecipe.class;
        List<List<CycleMaterial>> cycleInputs = fixed ? new ArrayList<>() : List.of();
        List<List<CycleMaterial>> cycleOutputs = fixed ? new ArrayList<>() : List.of();
        String[] cycleUnsupportedReason = { fixed ? "" : "Unverified recipe semantics" };
        int inputSlotCount = 0;
        boolean unsupportedInputs = false;
        for (IRecipeSlotView slot : layout.getRecipeSlotsView().getSlotViews()) {
            RecipeIngredientRole role = slot.getRole();
            // JEI catalysts are machines/tools and are not consumed materials.
            if (role != RecipeIngredientRole.INPUT && role != RecipeIngredientRole.OUTPUT) {
                continue;
            }
            boolean isInput = role == RecipeIngredientRole.INPUT;
            int inputSlotIndex = isInput ? inputSlotCount++ : -1;
            List<? extends ITypedIngredient<?>> slotIngredients = slot.getAllIngredients().toList();
            Map<String, ItemStack> displayed = displayedStacksByKey(slotIngredients, isInput);
            if (fixed) {
                List<CycleMaterial> cycleAlternatives = cycleMaterials(slotIngredients, isInput, cycleUnsupportedReason);
                if (isInput) cycleInputs.add(cycleAlternatives);
                else cycleOutputs.add(cycleAlternatives);
            }
            if (displayed.isEmpty()) {
                if (isInput && !slotIngredients.isEmpty()) {
                    unsupportedInputs = true;
                }
                continue;
            }
            if (isInput) {
                addRecipeInput(groupedInputs, displayed, inputSlotIndex);
            } else {
                outputSlots.add(List.copyOf(displayed.values()));
                for (Map.Entry<String, ItemStack> entry : displayed.entrySet()) {
                    merge(outputs, entry.getKey(), entry.getValue());
                }
            }
        }
        List<RecipeInput> inputs = new ArrayList<>(groupedInputs.size());
        for (MutableRecipeInput group : groupedInputs.values()) {
            inputs.add(group.freeze());
        }
        if (unsupportedInputs && cycleUnsupportedReason[0].isEmpty()) {
            cycleUnsupportedReason[0] = "Unsupported input ingredient";
        }
        if (fixed && cycleUnsupportedReason[0].isEmpty()) {
            for (List<CycleMaterial> slot : cycleOutputs) {
                if (slot.size() != 1) {
                    cycleUnsupportedReason[0] = "Output slot has mutually exclusive alternatives";
                    break;
                }
            }
        }
        RecipeSnapshot snapshot = new RecipeSnapshot(ref, inputs, inputSlotCount, unsupportedInputs,
            List.copyOf(outputs.values()), List.copyOf(outputSlots), cycleInputs, cycleOutputs, cycleUnsupportedReason[0]);
        RECIPE_SNAPSHOT_CACHE.put(ref, snapshot);
        return snapshot;
    }

    private static void addRecipeInput(
        Map<String, MutableRecipeInput> groupedInputs,
        Map<String, ItemStack> unique,
        int inputSlotIndex
    ) {
        if (unique.isEmpty()) return;
        String signature = unique.entrySet().stream()
            .map(entry -> entry.getKey() + "=" + entry.getValue().getCount())
            .sorted().collect(java.util.stream.Collectors.joining("\u001F"));
        groupedInputs.computeIfAbsent(signature, ignored -> new MutableRecipeInput()).merge(unique, inputSlotIndex);
    }

    private static List<ItemStack> displayedStacks(IRecipeSlotView slot, boolean input) {
        return List.copyOf(displayedStacksByKey(slot.getAllIngredients().toList(), input).values());
    }

    private static Map<String, ItemStack> displayedStacksByKey(
        List<? extends ITypedIngredient<?>> ingredients,
        boolean input
    ) {
        var stacks = new LinkedHashMap<String, ItemStack>();
        java.util.function.Consumer<ItemStack> add = item -> stacks.putIfAbsent(IngredientKeys.ingredientKey(item), item);
        for (var entry : ingredients) {
            if (entry == null) continue;
            var raw = entry.getItemStack().or(() -> entry.getIngredient(VanillaTypes.ITEM_STACK));
            if (raw.isPresent()) {
                raw.filter(item -> !item.isEmpty()).map(ItemStack::copy).ifPresent(add);
            } else {
                FluidRecipeIntegration.representativeContainer(entry).ifPresent(add);
                if (input) FluidRecipeIntegration.containerCandidate(entry).ifPresent(add);
            }
        }
        if (input && stacks.isEmpty()) {
            var user = net.minecraft.client.Minecraft.getInstance().player;
            if (user != null) ingredients.stream().filter(java.util.Objects::nonNull)
                .flatMap(entry -> FluidRecipeIntegration.matchingContainers(user, entry).stream())
                .map(TreeStacks::copyStack).forEach(add);
        }
        return stacks;
    }

    /**
     * Returns every concrete item candidate exposed by a recipe input slot.
     * Transfer code must use the same expansion as tree construction; using
     * only {@link IRecipeSlotView#getItemStacks()} can leave a tag's first
     * (usually oak) entry as the accidental default.
     */
    public static List<ItemStack> candidateStacks(IRecipeSlotView slot) {
        return slot == null ? List.of() : displayedStacks(slot, true);
    }

    static final class MutableRecipeInput {
        private final Map<String, ItemStack> alternatives = new LinkedHashMap<>();
        private final List<Integer> slotIndexes = new ArrayList<>();

        private void merge(Map<String, ItemStack> additions, int index) {
            slotIndexes.add(index);
            additions.forEach((key, stack) -> RecipeLookup.merge(alternatives, key, stack));
        }

        private RecipeInput freeze() {
            return new RecipeInput(List.copyOf(alternatives.values()), slotIndexes);
        }
    }

    private static void merge(Map<String, ItemStack> totals, String id, ItemStack addition) {
        totals.compute(id, (key, previous) -> {
            if (previous == null) return TreeStacks.copyStack(addition);
            previous.grow(addition.getCount());
            return previous;
        });
    }

    @SuppressWarnings("unchecked")
    private static RecipeRef ref(IRecipeCategory<?> type, Object value) {
        var name = ((IRecipeCategory<Object>) type).getRegistryName(value);
        String id = name == null ? "" : name.toString();
        String suffix = id.isEmpty() ? "runtime/" + System.identityHashCode(value) : id;
        return new RecipeRef(type, value, type.getRecipeType().getUid() + "|" + suffix, id);
    }
}
