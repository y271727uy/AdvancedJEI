package com.y271727uy.advancedjei.feature.recipetree.integration;

import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.google.common.collect.MapMaker;
import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;



import mezz.jei.api.forge.ForgeTypes;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.IIngredientRenderer;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.material.Fluid;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.IdentityHashMap;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Client-side bridge between JEI fluid ingredients and filled item containers. */
public final class FluidRecipeIntegration {
    // Weak identity keys prevent transient copied ItemStacks from leaking across frames.
    private static final Map<ItemStack, FluidStack> DISPLAY_FLUIDS = new MapMaker().weakKeys().makeMap();
    private static final Set<Item> NON_FLUID_ITEMS = ConcurrentHashMap.newKeySet();
    private static final Map<String, ItemStack> FLUID_REPRESENTATIONS = new ConcurrentHashMap<>();
    private static final List<String> FLUID_ACCESSOR_NAMES = List.of(
        "getFluidStack", "getReadOnlyStack", "getRenderStack", "getStack",
        "toFluidStack", "toStack", "getInstance", "getIngredient", "getResource",
        "getFluidResource", "getFluid", "fluid", "getWhat", "getKey", "getSource"
    );
    private static final Map<Class<?>, List<Method>> FLUID_ACCESSORS = new ConcurrentHashMap<>();

    private FluidRecipeIntegration() {
    }

    /** A loader-neutral description of a fluid value returned by an optional storage API. */
    public record FluidInfo(String key, long amount) {
    }

    /** Reflectively unwraps optional AE/RS/Beyond/Integrated fluid wrappers. */
    public static Optional<FluidInfo> describeFluid(Object value) {
        return describeFluid(value, Collections.newSetFromMap(new IdentityHashMap<>()), 0);
    }

    private static Optional<FluidInfo> describeFluid(Object value, Set<Object> seen, int depth) {
        if (value == null || depth > 4 || !seen.add(value)) {
            return Optional.empty();
        }
        if (value instanceof FluidStack stack) {
            if (stack.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new FluidInfo(
                "fluid:" + BuiltInRegistries.FLUID.getKey(stack.getFluid()),
                Math.max(0L, stack.getAmount())
            ));
        }
        if (value instanceof ItemStack stack) {
            return displayFluid(stack).map(fluid -> new FluidInfo(
                "fluid:" + BuiltInRegistries.FLUID.getKey(fluid.getFluid()),
                Math.max(0L, fluid.getAmount())
            ));
        }
        if (value instanceof Fluid fluid) {
            return Optional.of(new FluidInfo(
                "fluid:" + BuiltInRegistries.FLUID.getKey(fluid),
                0L
            ));
        }
        for (Method method : FLUID_ACCESSORS.computeIfAbsent(value.getClass(), FluidRecipeIntegration::findFluidAccessors)) {
            try {
                Optional<FluidInfo> result = describeFluid(method.invoke(value), seen, depth + 1);
                if (result.isPresent()) {
                    return result;
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                // Try the next optional accessor.
            }
        }
        return Optional.empty();
    }

    private static List<Method> findFluidAccessors(Class<?> type) {
        List<Method> methods = new ArrayList<>();
        for (String name : FLUID_ACCESSOR_NAMES) {
            try {
                Method method = type.getMethod(name);
                try {
                    method.trySetAccessible();
                } catch (RuntimeException ignored) {
                    // Public methods remain invokable when access is restricted.
                }
                methods.add(method);
            } catch (NoSuchMethodException | SecurityException ignored) {
                // Optional wrapper API; try the next accessor.
            }
        }
        return List.copyOf(methods);
    }

    public static void clear() {
        DISPLAY_FLUIDS.clear();
        NON_FLUID_ITEMS.clear();
        FLUID_REPRESENTATIONS.clear();
        FLUID_ACCESSORS.clear();
    }

    public static Optional<FluidStack> fluid(ITypedIngredient<?> ingredient) {
        return ingredient == null
            ? Optional.empty()
            : ingredient.getIngredient(ForgeTypes.FLUID_STACK);
    }

    public static Optional<ITypedIngredient<?>> scaled(
        ITypedIngredient<?> ingredient,
        int batches,
        IIngredientManager manager
    ) {
        Optional<FluidStack> value = fluid(ingredient);
        if (value.isEmpty() || batches <= 1) {
            return Optional.ofNullable(ingredient);
        }
        long amount = (long) value.get().getAmount() * batches;
        if (amount > Integer.MAX_VALUE) {
            return Optional.of(ingredient);
        }
        FluidStack copy = value.get().copy();
        copy.setAmount((int) amount);
        return manager.createTypedIngredient(ForgeTypes.FLUID_STACK, copy)
            .map(stack -> (ITypedIngredient<?>) stack);
    }

    public record InventoryFluidContainer(ItemStack stack, FluidStack contained) {
    }

    public static List<InventoryFluidContainer> scanInventoryFluidContainers(Player player) {
        if (player == null) {
            return List.of();
        }
        List<InventoryFluidContainer> containers = new ArrayList<>();
        for (ItemStack inventoryStack : player.getInventory().items) {
            if (inventoryStack.isEmpty()) {
                continue;
            }
            if (!inventoryStack.hasTag() && NON_FLUID_ITEMS.contains(inventoryStack.getItem())) {
                continue;
            }
            IFluidHandler handler = inventoryStack.getCapability(ForgeCapabilities.FLUID_HANDLER_ITEM).resolve().orElse(null);
            if (handler == null) {
                continue;
            }
            FluidStack contained = handler.drain(Integer.MAX_VALUE, IFluidHandler.FluidAction.SIMULATE);
            if (contained != null && !contained.isEmpty()) {
                containers.add(new InventoryFluidContainer(inventoryStack, contained));
            }
        }
        return containers.isEmpty() ? List.of() : List.copyOf(containers);
    }

    public static List<ItemStack> matchingContainers(
        List<InventoryFluidContainer> inventoryContainers,
        FluidStack required,
        int batches
    ) {
        if (inventoryContainers == null || inventoryContainers.isEmpty() || required == null || required.isEmpty()) {
            return List.of();
        }
        int requiredAmount = safeAmount(required.getAmount(), batches);
        for (InventoryFluidContainer entry : inventoryContainers) {
            if (!entry.contained().isFluidEqual(required)) {
                continue;
            }
            int perContainer = Math.max(1, entry.contained().getAmount());
            int containers = (int) Math.min(Integer.MAX_VALUE,
                Math.max(1L, ((long) requiredAmount + perContainer - 1L) / perContainer));
            if (containers <= entry.stack().getCount()) {
                ItemStack candidate = entry.stack().copy();
                candidate.setCount(containers);
                return List.of(candidate);
            }
        }
        return List.of();
    }

    public static List<ItemStack> matchingContainers(Player player, FluidStack required, int batches) {
        if (player == null || required == null || required.isEmpty()) {
            return List.of();
        }
        return matchingContainers(scanInventoryFluidContainers(player), required, batches);
    }

    public static List<ItemStack> matchingContainers(Player player, ITypedIngredient<?> ingredient) {
        return fluid(ingredient)
            .map(value -> matchingContainers(player, value, 1))
            .orElseGet(List::of);
    }

    public static Optional<ItemStack> representativeContainer(ITypedIngredient<?> ingredient) {
        return fluid(ingredient).map(value -> {
            // This is an internal bridge for item-slot transfer. The tree
            // renderer draws the registered FluidStack itself.
            var bucketItem = value.getFluid().getBucket();
            ItemStack bucket = new ItemStack(bucketItem == Items.AIR ? Items.BUCKET : bucketItem);
            int count = (int) Math.min(Integer.MAX_VALUE, containerCount(value.getAmount()));
            bucket.setCount(count);
            registerDisplay(bucket, value);
            return bucket;
        }).filter(stack -> !stack.isEmpty());
    }

    /** A real bucket/item candidate for a fluid ingredient. It deliberately
     * has no display registration, so its ingredient key remains the bucket
     * item rather than the synthetic fluid key. */
    public static Optional<ItemStack> containerCandidate(ITypedIngredient<?> ingredient) {
        return fluid(ingredient).map(value -> {
            var bucketItem = value.getFluid().getBucket();
            ItemStack bucket = new ItemStack(bucketItem == Items.AIR ? Items.BUCKET : bucketItem);
            bucket.setCount((int) Math.min(Integer.MAX_VALUE, containerCount(value.getAmount())));
            return bucket;
        }).filter(stack -> !stack.isEmpty());
    }

    private static void registerDisplay(ItemStack stack, FluidStack fluid) {
        if (stack == null || stack.isEmpty() || fluid == null || fluid.isEmpty()) {
            return;
        }
        DISPLAY_FLUIDS.put(stack, fluid.copy());
    }

    private static FluidStack rawTreeFluid(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        return DISPLAY_FLUIDS.get(stack);
    }

    public static Optional<FluidStack> displayFluid(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        FluidStack fluid = DISPLAY_FLUIDS.get(stack);
        if (fluid != null) {
            return Optional.of(fluid.copy());
        }
        boolean untagged = !stack.hasTag();
        if (untagged && NON_FLUID_ITEMS.contains(stack.getItem())) {
            return Optional.empty();
        }
        // Forge fluid handlers are commonly implemented for a single item.
        // Passing a stack with count > 1 can make the capability return an
        // empty handler even though every item carries the same fluid. Probe a
        // one-item copy for identity/highlight checks; callers that need the
        // total amount multiply the returned amount by the original count.
        ItemStack probe = stack;
        if (stack.getCount() > 1) {
            probe = stack.copy();
            probe.setCount(1);
        }
        IFluidHandler handler = probe.getCapability(ForgeCapabilities.FLUID_HANDLER_ITEM)
            .resolve().orElse(null);
        if (handler != null) {
            FluidStack contained = handler.drain(Integer.MAX_VALUE, IFluidHandler.FluidAction.SIMULATE);
            if (contained != null && !contained.isEmpty()) {
                return Optional.of(contained.copy());
            }
            return Optional.empty();
        }
        if (untagged) {
            NON_FLUID_ITEMS.add(stack.getItem());
        }
        return Optional.empty();
    }

    /** Fluid explicitly represented by a recipe-tree synthetic stack. */
    public static Optional<FluidStack> treeFluid(ItemStack stack) {
        FluidStack fluid = rawTreeFluid(stack);
        return fluid == null ? Optional.empty() : Optional.of(fluid.copy());
    }

    public static Optional<String> fluidKey(ItemStack stack) {
        FluidStack fluid = rawTreeFluid(stack);
        return fluid == null ? Optional.empty() : Optional.of(fluidKey(fluid));
    }

    public static String fluidKey(FluidStack value) {
        return value == null || value.isEmpty()
            ? ""
            : "fluid:" + net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(value.getFluid());
    }

    /** Returns the fluid key carried by a real container without converting it
     * into a synthetic tree stack. Used by inventory highlighting only. */
    public static Optional<String> displayFluidKey(ItemStack stack) {
        return displayFluid(stack)
            .map(FluidRecipeIntegration::fluidKey)
            .filter(key -> !key.isEmpty());
    }

    /** Creates a fluid-key alias for a real filled container in inventory. */
    public static Optional<ItemStack> fluidRepresentation(ItemStack stack) {
        if (rawTreeFluid(stack) != null) {
            return Optional.empty();
        }
        Optional<FluidStack> value = displayFluid(stack);
        if (value.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(cachedRepresentation(value.get()));
    }

    public static Optional<ITypedIngredient<?>> toTyped(IIngredientManager manager, ItemStack stack) {
        if (manager == null || stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        Optional<FluidStack> fluid = treeFluid(stack);
        if (fluid.isPresent()) {
            return manager.createTypedIngredient(ForgeTypes.FLUID_STACK, fluid.get())
                .map(value -> (ITypedIngredient<?>) value);
        }
        return manager.createTypedIngredient(VanillaTypes.ITEM_STACK, stack)
            .map(value -> (ITypedIngredient<?>) value);
    }

    public static long containerCount(long millibuckets) {
        return Math.max(1, (millibuckets + net.minecraftforge.fluids.FluidType.BUCKET_VOLUME - 1)
            / net.minecraftforge.fluids.FluidType.BUCKET_VOLUME);
    }

    /** Returns the actual fluid amount represented by every item in a stack. */
    public static long amountInContainers(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return 0L;
        }
        Optional<FluidStack> fluid = displayFluid(stack);
        if (fluid.isEmpty()) {
            return 0L;
        }
        try {
            return Math.multiplyExact(
                Math.max(0L, fluid.get().getAmount()),
                Math.max(1L, stack.getCount())
            );
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    /** Recreates a representative tree item for a fluid key reported by a network. */
    public static Optional<ItemStack> representativeForKey(String key, long amount) {
        if (key == null || !key.startsWith("fluid:") || amount <= 0) {
            return Optional.empty();
        }
        ResourceLocation id = ResourceLocation.tryParse(key.substring("fluid:".length()));
        if (id == null) {
            return Optional.empty();
        }
        Fluid fluid = BuiltInRegistries.FLUID.get(id);
        if (fluid == null || fluid == net.minecraft.world.level.material.Fluids.EMPTY) {
            return Optional.empty();
        }
        int safeAmount = (int) Math.min(Integer.MAX_VALUE, amount);
        FluidStack value = new FluidStack(fluid, safeAmount);
        return Optional.of(cachedRepresentation(value));
    }

    private static ItemStack cachedRepresentation(FluidStack value) {
        String cacheKey = fluidKey(value) + "|" + value.getAmount();
        ItemStack prototype = FLUID_REPRESENTATIONS.computeIfAbsent(cacheKey, ignored -> {
            var bucketItem = value.getFluid().getBucket();
            ItemStack bucket = new ItemStack(bucketItem == Items.AIR ? Items.BUCKET : bucketItem);
            registerDisplay(bucket, value);
            return bucket;
        });
        return copyWithDisplay(prototype);
    }

    /**
     * Converts the tree's synthetic container units back to the amount of
     * fluid represented by the original recipe slot.  A recipe slot carrying
     * 1500 mB is represented by two containers, so two tree units correspond
     * to 1500 mB rather than 3000 mB.
     */
    public static long amountForUnits(ItemStack stack, long units) {
        return units <= 0 ? 0 : amountForUnits(stack, PlannerAmount.of(units)).longValueSaturated();
    }

    public static PlannerAmount amountForUnits(ItemStack stack, PlannerAmount units) {
        if (stack == null || stack.isEmpty() || units.signum() <= 0) {
            return PlannerAmount.ZERO;
        }
        FluidStack fluid = rawTreeFluid(stack);
        if (fluid == null) {
            Optional<FluidStack> value = displayFluid(stack);
            if (value.isEmpty()) {
                return PlannerAmount.ZERO;
            }
            fluid = value.get();
        }
        return units.multiply(fluid.getAmount()).ceilDiv(PlannerAmount.of(Math.max(1, stack.getCount())));
    }

    /** Formats fluid quantities using JEI-style mB below one bucket and B above it. */
    public static String formatAmount(long millibuckets) {
        long value = Math.max(0, millibuckets);
        if (value < net.minecraftforge.fluids.FluidType.BUCKET_VOLUME) {
            return value + "mB";
        }
        return String.format(Locale.ROOT, "%.1fB",
            value / (double) net.minecraftforge.fluids.FluidType.BUCKET_VOLUME);
    }

    public static String formatAmount(PlannerAmount millibuckets) {
        if (millibuckets.fitsLong()) {
            return formatAmount(millibuckets.longValue());
        }
        return TreeAmounts.compact(millibuckets.divide(
            PlannerAmount.of(net.minecraftforge.fluids.FluidType.BUCKET_VOLUME))) + "B";
    }

    public static Optional<IFocus<FluidStack>> createOutputFocus(IJeiRuntime runtime, ItemStack stack) {
        Optional<FluidStack> value = treeFluid(stack);
        if (runtime == null || value.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(runtime.getJeiHelpers().getFocusFactory().createFocus(
                RecipeIngredientRole.OUTPUT,
                ForgeTypes.FLUID_STACK,
                value.get()
            ));
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    public static ItemStack copyWithDisplay(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack copy = stack.copy();
        FluidStack fluid = DISPLAY_FLUIDS.get(stack);
        if (fluid != null) {
            DISPLAY_FLUIDS.put(copy, fluid.copy());
        }
        return copy;
    }

    public static boolean render(GuiGraphics graphics, ItemStack stack, int x, int y) {
        FluidStack value = rawTreeFluid(stack);
        if (value == null) {
            return false;
        }
        IIngredientManager manager = DirectoryRecipePlugin.getJeiRuntime() == null
            ? null
            : DirectoryRecipePlugin.getJeiRuntime().getIngredientManager();
        if (manager == null) {
            return false;
        }
        IIngredientRenderer<FluidStack> renderer = manager.getIngredientRenderer(ForgeTypes.FLUID_STACK);
        renderer.render(graphics, value, x, y);
        return true;
    }

    public static boolean renderTooltip(GuiGraphics graphics, ItemStack stack, int mouseX, int mouseY) {
        FluidStack value = rawTreeFluid(stack);
        if (value == null) {
            return false;
        }
        IIngredientManager manager = DirectoryRecipePlugin.getJeiRuntime() == null
            ? null
            : DirectoryRecipePlugin.getJeiRuntime().getIngredientManager();
        if (manager == null) {
            return false;
        }
        IIngredientRenderer<FluidStack> renderer = manager.getIngredientRenderer(ForgeTypes.FLUID_STACK);
        List<Component> tooltip = renderer.getTooltip(value, TooltipFlag.Default.NORMAL);
        graphics.renderTooltip(Minecraft.getInstance().font, tooltip, Optional.empty(), mouseX, mouseY);
        return true;
    }

    private static int safeAmount(int amount, int batches) {
        long value = (long) Math.max(1, amount) * Math.max(1, batches);
        return (int) Math.min(Integer.MAX_VALUE, value);
    }
}
