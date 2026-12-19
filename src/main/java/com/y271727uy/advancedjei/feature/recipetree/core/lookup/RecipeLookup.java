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
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.Collection;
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

    public static boolean isSupported(IRecipeLayoutDrawable<?> layout) {
        if (layout == null || !isSupportedCategory(layout.getRecipeCategory())) {
            return false;
        }
        for (IRecipeSlotView slot : layout.getRecipeSlotsView().getSlotViews()) {
            if (slot.getRole() == RecipeIngredientRole.OUTPUT && slot.getAllIngredients().anyMatch(
                ingredient -> ingredient != null && (
                    ingredient.getItemStack().filter(stack -> !stack.isEmpty()).isPresent()
                    || ingredient.getIngredient(VanillaTypes.ITEM_STACK).filter(stack -> !stack.isEmpty()).isPresent()
                    || FluidRecipeIntegration.fluid(ingredient).filter(fluid -> !fluid.isEmpty()).isPresent()
                )
            )) {
                return true;
            }
        }
        return false;
    }

    public static boolean isSupportedCategory(IRecipeCategory<?> category) {
        if (category == null) {
            return false;
        }
        ResourceLocation recipeType = category.getRecipeType().getUid();
        return !recipeType.getPath().startsWith("tag_recipes/")
            && !Config.isRecipeTypeDisabled(recipeType);
    }

    public static Optional<ItemStack> firstOutput(IRecipeLayoutDrawable<?> layout) {
        if (layout == null || !isSupportedCategory(layout.getRecipeCategory())) {
            return Optional.empty();
        }
        return layout.getRecipeSlotsView().getSlotViews().stream()
            .filter(slot -> slot.getRole() == RecipeIngredientRole.OUTPUT)
            .flatMap(slot -> displayedStacks(slot, false).stream())
            .filter(stack -> !stack.isEmpty())
            .findFirst()
            .map(TreeStacks::copyStack);
    }

    public static RecipeRef recipeRef(IRecipeLayoutDrawable<?> layout) {
        return ref(layout.getRecipeCategory(), layout.getRecipe());
    }

    public static Optional<RecipeSnapshot> snapshot(IRecipeLayoutDrawable<?> layout) {
        if (layout == null || !isSupportedCategory(layout.getRecipeCategory())) {
            return Optional.empty();
        }
        RecipeRef ref = recipeRef(layout);
        RecipeSnapshot cached = RECIPE_SNAPSHOT_CACHE.get(ref);
        if (cached != null) {
            return Optional.of(cached);
        }
        if (!isSupported(layout)) {
            return Optional.empty();
        }

        return layoutForSnapshot(ref).map(canonical -> snapshot(ref, canonical));
    }

    public static RecipeSnapshot snapshot(RecipeRef ref) {
        if (ref == null) {
            return null;
        }
        RecipeSnapshot cached = RECIPE_SNAPSHOT_CACHE.get(ref);
        if (cached != null) {
            return cached;
        }
        return layoutForSnapshot(ref)
            .map(layout -> snapshot(ref, layout))
            .orElse(null);
    }

    private static Optional<IRecipeLayoutDrawable<?>> layoutForSnapshot(RecipeRef ref) {
        IRecipeLayoutDrawable<?> cached = LAYOUT_CACHE.get(ref);
        if (cached != null) {
            return Optional.of(cached);
        }
        return createTransientLayout(ref);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Optional<IRecipeLayoutDrawable<?>> createTransientLayout(RecipeRef ref) {
        IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime == null || ref == null || !isSupportedCategory(ref.category())
            || mezz.jei.common.Internal.getOptionalJeiRuntime().isEmpty()) {
            return Optional.empty();
        }
        IFocusGroup emptyFocus = runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup();
        Optional<IRecipeLayoutDrawable<Object>> layout = runtime.getRecipeManager().createRecipeLayoutDrawable(
            (IRecipeCategory) ref.category(),
            ref.recipe(),
            emptyFocus
        );
        return (Optional) layout;
    }

    public static Optional<IRecipeLayoutDrawable<?>> createLayout(RecipeRef ref) {
        if (ref == null || !isSupportedCategory(ref.category())) {
            return Optional.empty();
        }
        IRecipeLayoutDrawable<?> cached = LAYOUT_CACHE.get(ref);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<IRecipeLayoutDrawable<?>> layout = createTransientLayout(ref);
        layout.ifPresent(value -> LAYOUT_CACHE.put(ref, value));
        return layout;
    }

    public static List<RecipeRef> candidates(ItemStack target) {
        IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime == null || target == null || target.isEmpty()) {
            return List.of();
        }

        String cacheKey = IngredientKeys.ingredientKey(target);
        List<RecipeRef> cached = CANDIDATE_CACHE.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        IRecipeManager manager = runtime.getRecipeManager();
        Optional<IFocus<net.minecraftforge.fluids.FluidStack>> fluidFocus = FluidRecipeIntegration.createOutputFocus(runtime, target);
        Optional<IFocus<ItemStack>> itemFocus = fluidFocus.isPresent() ? Optional.empty() : createOutputFocus(runtime, target);
        IFocus<?> focus = fluidFocus.isPresent() ? fluidFocus.get() : itemFocus.orElse(null);
        if (focus == null) {

            CANDIDATE_CACHE.put(cacheKey, List.of());
            return List.of();
        }

        List<RecipeRef> result = new ArrayList<>();
        manager.createRecipeCategoryLookup()
            .limitFocus(List.of(focus))
            .get()
            .filter(RecipeLookup::isSupportedCategory)
            .forEach(category -> addCandidates(manager, category, focus, result));
        List<RecipeRef> immutable = List.copyOf(result);
        CANDIDATE_CACHE.put(cacheKey, immutable);
        return immutable;
    }

    /**
     * Creates an output focus for a tree target while tolerating invalid
     * ItemStacks supplied by third-party recipe categories. JEI's public focus
     * API throws IllegalArgumentException for those values.
     */
    public static Optional<IFocus<ItemStack>> createOutputFocus(IJeiRuntime runtime, ItemStack target) {
        if (runtime == null || target == null || target.isEmpty()) {
            return Optional.empty();
        }
        ItemStack focusStack = target.copy();
        focusStack.setCount(1);
        try {
            return Optional.of(runtime.getJeiHelpers().getFocusFactory().createFocus(
                RecipeIngredientRole.OUTPUT,
                VanillaTypes.ITEM_STACK,
                focusStack
            ));
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    public static List<RecipeSnapshot> candidateSnapshots(ItemStack target) {
        String key = IngredientKeys.ingredientKey(target);
        List<RecipeSnapshot> cached = SNAPSHOT_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        List<RecipeSnapshot> snapshots = candidates(target).stream()
            .map(RecipeLookup::snapshot)
            .filter(snapshot -> snapshot != null && snapshot.produces(key))
            .toList();
        // Recipe layouts are expensive to create. Reuse them for all inputs
        // that ask for the same ingredient during one or more tree builds.
        // The cache is cleared whenever JEI rebuilds its runtime.
        SNAPSHOT_CACHE.put(key, snapshots);
        return snapshots;
    }

    public static void clearCaches() {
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

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void addCandidates(
        IRecipeManager manager,
        IRecipeCategory<?> category,
        IFocus<?> focus,
        List<RecipeRef> result
    ) {
        RecipeType type = category.getRecipeType();
        manager.createRecipeLookup(type)
            .limitFocus((Collection) List.of(focus))
            .get()
            .forEach(recipe -> result.add(ref(category, recipe)));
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
        if (unique.isEmpty()) {
            return;
        }
        String signature;
        if (unique.size() == 1) {
            Map.Entry<String, ItemStack> only = unique.entrySet().iterator().next();
            signature = only.getKey() + "=" + only.getValue().getCount();
        } else {
            List<String> parts = new ArrayList<>(unique.size());
            for (Map.Entry<String, ItemStack> entry : unique.entrySet()) {
                parts.add(entry.getKey() + "=" + entry.getValue().getCount());
            }
            parts.sort(String::compareTo);
            signature = String.join("\u001F", parts);
        }
        MutableRecipeInput group = groupedInputs.get(signature);
        if (group == null) {
            groupedInputs.put(signature, new MutableRecipeInput(unique, inputSlotIndex));
        } else {
            group.merge(unique, inputSlotIndex);
        }
    }

    private static List<ItemStack> displayedStacks(IRecipeSlotView slot, boolean input) {
        return List.copyOf(displayedStacksByKey(slot.getAllIngredients().toList(), input).values());
    }

    private static Map<String, ItemStack> displayedStacksByKey(
        List<? extends ITypedIngredient<?>> ingredients,
        boolean input
    ) {
        Map<String, ItemStack> unique = new LinkedHashMap<>();
        for (ITypedIngredient<?> ingredient : ingredients) {
            if (ingredient == null) {
                continue;
            }
            Optional<ItemStack> item = ingredient.getItemStack();
            if (item.isEmpty()) {
                item = ingredient.getIngredient(VanillaTypes.ITEM_STACK);
            }
            if (item.isPresent()) {
                ItemStack raw = item.get();
                if (!raw.isEmpty()) {
                    ItemStack copy = raw.copy();
                    unique.putIfAbsent(IngredientKeys.ingredientKey(copy), copy);
                }
                continue;
            }
            Optional<ItemStack> fluidRep = FluidRecipeIntegration.representativeContainer(ingredient);
            if (fluidRep.isPresent()) {
                ItemStack stack = fluidRep.get();
                unique.putIfAbsent(IngredientKeys.ingredientKey(stack), stack);
            }
            if (input) {
                Optional<ItemStack> container = FluidRecipeIntegration.containerCandidate(ingredient);
                if (container.isPresent()) {
                    ItemStack stack = container.get();
                    unique.putIfAbsent(IngredientKeys.ingredientKey(stack), stack);
                }
            }
        }
        if (input && unique.isEmpty()) {
            var player = net.minecraft.client.Minecraft.getInstance().player;
            if (player != null) {
                for (ITypedIngredient<?> ingredient : ingredients) {
                    if (ingredient == null) {
                        continue;
                    }
                    for (ItemStack stack : FluidRecipeIntegration.matchingContainers(player, ingredient)) {
                        ItemStack displayed = FluidRecipeIntegration.copyWithDisplay(stack);
                        unique.putIfAbsent(IngredientKeys.ingredientKey(displayed), displayed);
                    }
                }
            }
        }
        return unique;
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

        private MutableRecipeInput(Map<String, ItemStack> alternatives, int slotIndex) {
            merge(alternatives, slotIndex);
        }

        private void merge(Map<String, ItemStack> additions, int slotIndex) {
            slotIndexes.add(slotIndex);
            for (Map.Entry<String, ItemStack> entry : additions.entrySet()) {
                String key = entry.getKey();
                ItemStack addition = entry.getValue();
                ItemStack current = alternatives.get(key);
                if (current == null) {
                    alternatives.put(key, TreeStacks.copyStack(addition));
                } else {
                    current.setCount(current.getCount() + addition.getCount());
                }
            }
        }

        private RecipeInput freeze() {
            return new RecipeInput(List.copyOf(alternatives.values()), slotIndexes);
        }
    }

    private static void merge(Map<String, ItemStack> destination, String key, ItemStack stack) {
        ItemStack existing = destination.get(key);
        if (existing == null) {
            destination.put(key, TreeStacks.copyStack(stack));
        } else {
            existing.setCount(existing.getCount() + stack.getCount());
        }
    }

    private static RecipeRef ref(IRecipeCategory<?> category, Object recipe) {
        @SuppressWarnings({"rawtypes", "unchecked"})
        ResourceLocation id = ((IRecipeCategory) category).getRegistryName(recipe);
        String registryId = id == null ? "" : id.toString();
        String identity = registryId.isEmpty() ? "runtime/" + System.identityHashCode(recipe) : registryId;
        String key = category.getRecipeType().getUid() + "|" + identity;
        return new RecipeRef(category, recipe, key, registryId);
    }
}
