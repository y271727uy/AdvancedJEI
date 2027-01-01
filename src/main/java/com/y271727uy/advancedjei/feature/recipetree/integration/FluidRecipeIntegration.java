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
import net.minecraft.world.entity.player.Player;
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
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidType;
import java.util.function.BiConsumer;

public final class FluidRecipeIntegration {
    private static final String PREFIX = "fluid:";
    private static final int BUCKET = FluidType.BUCKET_VOLUME;
    // A display stack owns no extra NBT. Its identity distinguishes it from a real bucket.
    private static final Map<ItemStack, FluidStack> displays = new MapMaker().weakKeys().makeMap();

    private FluidRecipeIntegration() {}

    public record FluidInfo(String key, long amount) {}
    public record InventoryFluidContainer(ItemStack stack, FluidStack contained) {
        private Optional<ItemStack> supply(FluidStack target, long demand) {
            int volume = contained.getAmount();
            if (volume <= 0 || !contained.isFluidEqual(target)) return Optional.empty();
            long count = 1 + (demand - 1) / volume;
            return count > stack.getCount() ? Optional.empty() : Optional.of(stack.copyWithCount((int) count));
        }
    }

    public static void clear() {
        displays.clear();
    }

    private static String identifier(Fluid type) {
        return PREFIX + BuiltInRegistries.FLUID.getKey(type);
    }

    public static String fluidKey(FluidStack value) {
        return value != null && !value.isEmpty() ? identifier(value.getFluid()) : "";
    }

    private static boolean present(ItemStack item) {
        return item != null && !item.isEmpty();
    }

    private static Optional<FluidStack> marker(ItemStack item) {
        return present(item) ? Optional.ofNullable(displays.get(item)) : Optional.empty();
    }

    public static Optional<String> fluidKey(ItemStack stack) {
        return marker(stack).map(FluidRecipeIntegration::fluidKey);
    }

    public static Optional<FluidStack> treeFluid(ItemStack stack) {
        return marker(stack).map(FluidStack::copy);
    }

    public static ItemStack copyWithDisplay(ItemStack stack) {
        if (!present(stack)) return ItemStack.EMPTY;
        var duplicate = stack.copy();
        // Internal values are read-only. Public accessors hand out copies.
        marker(stack).ifPresent(value -> displays.put(duplicate, value));
        return duplicate;
    }

    private static Optional<FluidStack> contents(ItemStack item) {
        if (!present(item)) return Optional.empty();
        var single = item.getCount() == 1 ? item : item.copyWithCount(1);
        return single.getCapability(ForgeCapabilities.FLUID_HANDLER_ITEM).resolve()
            .map(tank -> tank.drain(Integer.MAX_VALUE, IFluidHandler.FluidAction.SIMULATE))
            .filter(value -> !value.isEmpty())
            .map(FluidStack::copy);
    }

    public static Optional<FluidStack> displayFluid(ItemStack stack) {
        return treeFluid(stack).or(() -> contents(stack));
    }

    public static Optional<String> displayFluidKey(ItemStack stack) {
        return displayFluid(stack).map(FluidRecipeIntegration::fluidKey);
    }

    public static List<InventoryFluidContainer> scanInventoryFluidContainers(Player player) {
        if (player == null) return List.of();
        var found = new ArrayList<InventoryFluidContainer>();
        for (var item : player.getInventory().items) {
            contents(item).ifPresent(value -> found.add(new InventoryFluidContainer(item, value)));
        }
        return List.copyOf(found);
    }

    public static List<ItemStack> matchingContainers(List<InventoryFluidContainer> inventory,
                                                       FluidStack required, int batches) {
        if (inventory == null || required == null || required.isEmpty()) return List.of();
        long demand = (long) required.getAmount() * Math.max(batches, 1);
        return inventory.stream().map(slot -> slot.supply(required, demand))
            .flatMap(Optional::stream).limit(1).toList();
    }

    public static List<ItemStack> matchingContainers(Player player, FluidStack required, int batches) {
        if (required == null || required.isEmpty()) return List.of();
        var inventory = scanInventoryFluidContainers(player);
        return matchingContainers(inventory, required, batches);
    }

    public static List<ItemStack> matchingContainers(Player player, ITypedIngredient<?> ingredient) {
        return matchingContainers(player, fluid(ingredient).orElse(null), 1);
    }

    private static ItemStack bucket(FluidStack value, int count, boolean synthetic) {
        var item = value.getFluid().getBucket();
        var result = new ItemStack(item == Items.AIR ? Items.BUCKET : item, count);
        if (synthetic) displays.put(result, value.copy());
        return result;
    }

    private static Optional<ItemStack> asBuckets(ITypedIngredient<?> ingredient, boolean synthetic) {
        return fluid(ingredient).filter(value -> !value.isEmpty())
            .map(value -> bucket(value, (int) containerCount(value.getAmount()), synthetic));
    }

    public static Optional<ItemStack> representativeContainer(ITypedIngredient<?> ingredient) {
        return asBuckets(ingredient, true);
    }

    public static Optional<ItemStack> containerCandidate(ITypedIngredient<?> ingredient) {
        return asBuckets(ingredient, false);
    }

    public static Optional<ItemStack> fluidRepresentation(ItemStack stack) {
        if (marker(stack).isPresent()) return Optional.empty();
        return contents(stack).map(value -> bucket(value, 1, true));
    }

    public static Optional<ItemStack> representativeForKey(String key, long amount) {
        if (amount < 1 || key == null || !key.startsWith(PREFIX)) return Optional.empty();
        int volume = (int) Math.min(amount, Integer.MAX_VALUE);
        return Optional.ofNullable(ResourceLocation.tryParse(key.substring(PREFIX.length())))
            .flatMap(BuiltInRegistries.FLUID::getOptional)
            .filter(type -> type != Fluids.EMPTY)
            .map(type -> bucket(new FluidStack(type, volume), 1, true));
    }

    public static long containerCount(long millibuckets) {
        return millibuckets <= 0 ? 1 : 1 + (millibuckets - 1) / BUCKET;
    }

    public static long amountInContainers(ItemStack stack) {
        return displayFluid(stack).map(value -> (long) stack.getCount() * value.getAmount()).orElse(0L);
    }

    public static long amountForUnits(ItemStack stack, long units) {
        if (units < 1) return 0L;
        var total = amountForUnits(stack, PlannerAmount.of(units));
        return total.longValueSaturated();
    }

    public static PlannerAmount amountForUnits(ItemStack stack, PlannerAmount units) {
        if (units.signum() < 1) return PlannerAmount.ZERO;
        // A synthetic stack may spread one recipe slot over several bucket icons.
        return marker(stack).or(() -> contents(stack)).map(value -> {
            var volume = units.multiply(value.getAmount());
            return volume.ceilDiv(PlannerAmount.of(stack.getCount()));
        }).orElse(PlannerAmount.ZERO);
    }

    public static String formatAmount(long millibuckets) {
        if (millibuckets < BUCKET) return Math.max(0L, millibuckets) + "mB";
        return String.format(Locale.ROOT, "%.1fB", millibuckets / (double) BUCKET);
    }

    public static String formatAmount(PlannerAmount millibuckets) {
        if (millibuckets.fitsLong()) return formatAmount(millibuckets.longValue());
        var whole = millibuckets.divide(PlannerAmount.of(BUCKET));
        return TreeAmounts.compact(whole) + "B";
    }

    public static Optional<FluidStack> fluid(ITypedIngredient<?> ingredient) {
        return Optional.ofNullable(ingredient).flatMap(entry -> entry.getIngredient(ForgeTypes.FLUID_STACK));
    }

    private static Optional<ITypedIngredient<?>> typedFluid(IIngredientManager manager, FluidStack value) {
        return manager.createTypedIngredient(ForgeTypes.FLUID_STACK, value).map(entry -> entry);
    }

    public static Optional<ITypedIngredient<?>> scaled(ITypedIngredient<?> ingredient, int batches,
                                                       IIngredientManager manager) {
        var original = fluid(ingredient).orElse(null);
        if (original == null || batches < 2 || original.getAmount() > Integer.MAX_VALUE / batches) {
            return Optional.ofNullable(ingredient);
        }
        var expanded = original.copy();
        expanded.setAmount(batches * original.getAmount());
        return typedFluid(manager, expanded);
    }

    public static Optional<ITypedIngredient<?>> toTyped(IIngredientManager manager, ItemStack stack) {
        if (manager == null || !present(stack)) return Optional.empty();
        var value = treeFluid(stack);
        if (value.isPresent()) return typedFluid(manager, value.get());
        return manager.createTypedIngredient(VanillaTypes.ITEM_STACK, stack).map(entry -> entry);
    }

    public static Optional<IFocus<FluidStack>> createOutputFocus(IJeiRuntime runtime, ItemStack stack) {
        if (runtime == null) return Optional.empty();
        return treeFluid(stack).flatMap(value -> {
            try {
                var factory = runtime.getJeiHelpers().getFocusFactory();
                return Optional.of(factory.createFocus(RecipeIngredientRole.OUTPUT, ForgeTypes.FLUID_STACK, value));
            } catch (IllegalArgumentException unsupported) {
                return Optional.empty();
            }
        });
    }

    private static boolean draw(ItemStack item, BiConsumer<IIngredientRenderer<FluidStack>, FluidStack> action) {
        var value = marker(item);
        if (value.isEmpty()) return false;
        var jei = DirectoryRecipePlugin.getJeiRuntime();
        if (jei == null || jei.getIngredientManager() == null) return false;
        action.accept(jei.getIngredientManager().getIngredientRenderer(ForgeTypes.FLUID_STACK), value.get());
        return true;
    }

    public static boolean render(GuiGraphics graphics, ItemStack stack, int x, int y) {
        return draw(stack, (renderer, value) -> renderer.render(graphics, value, x, y));
    }

    public static boolean renderTooltip(GuiGraphics graphics, ItemStack stack, int mouseX, int mouseY) {
        return draw(stack, (renderer, value) -> {
            var lines = renderer.getTooltip(value, TooltipFlag.Default.NORMAL);
            var font = Minecraft.getInstance().font;
            graphics.renderTooltip(font, lines, Optional.empty(), mouseX, mouseY);
        });
    }

    // Storage mods expose different wrapper types. Cache their public accessors per class.
    private static final ClassValue<List<Method>> readers = new ClassValue<>() {
        @Override
        protected List<Method> computeValue(Class<?> type) {
            var result = new ArrayList<Method>();
            String names = "getFluidStack getReadOnlyStack getRenderStack getStack toFluidStack toStack "
                + "getInstance getIngredient getResource getFluidResource getFluid fluid getWhat getKey getSource";
            for (String name : names.split(" ")) {
                try {
                    var reader = type.getMethod(name);
                    result.add(reader);
                    reader.trySetAccessible();
                } catch (NoSuchMethodException | SecurityException unavailable) {
                    // Optional API.
                }
            }
            return List.copyOf(result);
        }
    };

    public static Optional<FluidInfo> describeFluid(Object value) {
        var visited = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        return Optional.ofNullable(unwrap(value, visited, 4));
    }

    private static FluidInfo unwrap(Object source, Set<Object> visited, int remaining) {
        if (source == null || !visited.add(source)) return null;
        if (source instanceof Fluid type) return new FluidInfo(identifier(type), 0);
        if (source instanceof ItemStack item) return displayFluid(item).map(FluidRecipeIntegration::info).orElse(null);
        if (source instanceof FluidStack value) return value.isEmpty() ? null : info(value);
        if (remaining == 0) return null;
        for (var reader : readers.get(source.getClass())) {
            try {
                var found = unwrap(reader.invoke(source), visited, remaining - 1);
                if (found != null) return found;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                // A wrapper may support only some of its advertised conversions.
            }
        }
        return null;
    }

    private static FluidInfo info(FluidStack value) {
        return new FluidInfo(fluidKey(value), value.getAmount());
    }
}
