package com.y271727uy.advancedjei.feature.recipetree.transfer;

import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import com.y271727uy.advancedjei.mixin.jei.library.transfer.BasicRecipeTransferHandlerAccessor;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandler;
import mezz.jei.api.recipe.transfer.IRecipeTransferInfo;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.common.Internal;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.lang.reflect.Field;
import java.util.stream.Stream;

final class TransferExecutor {
    private TransferExecutor() {}

    @SuppressWarnings({"rawtypes", "unchecked"})
    static boolean runTransfer(IRecipeLayoutDrawable<?> layout, List<String> keys, int batches, boolean maximum) {
        var client = Minecraft.getInstance();
        var jei = DirectoryRecipePlugin.getJeiRuntime();
        if (batches < 1 || layout == null || jei == null || client.player == null
            || client.gameMode == null || client.level == null) return false;

        var screen = TransferScreens.containerScreen();
        var menu = client.player.containerMenu;
        if (screen == null || menu != screen.getMenu()) return false;
        var service = Internal.getJeiRuntime().getRecipeTransferManager();
        IRecipeTransferHandler handler = (IRecipeTransferHandler) service
            .getRecipeTransferHandler(menu, (IRecipeCategory) layout.getRecipeCategory()).orElse(null);
        if (handler == null) return false;

        var request = new Request(client.player, menu, layout.getRecipe(), handler, batches, maximum);
        var inputs = new Inputs(jei, request, keys);
        var views = inputs.prepare(layout.getRecipeSlotsView());
        if (!request.invoke(views, false)) return false;
        if (batches > 1 && !inputs.hasFluid) {
            var outcome = request.fill(inputs.items);
            if (outcome != Outcome.DELEGATE) return outcome == Outcome.DONE;
        }
        return request.invoke(views, true);
    }

    private enum Outcome { DELEGATE, FAILED, DONE }
    private record Choice(IRecipeSlotView view, String key) {
        Optional<ItemStack> item() {
            return view.getItemStacks().filter(stack -> !stack.isEmpty() && accepts(stack))
                .findFirst().map(ItemStack::copy);
        }

        boolean accepts(ItemStack item) {
            return key.isEmpty() || key.equals(IngredientKeys.ingredientKey(item));
        }
    }

    private record Order(Slot destination, ItemStack example, int quantity, String key) {}

    private record Request(Player player, AbstractContainerMenu menu, Object recipe,
                           IRecipeTransferHandler<AbstractContainerMenu, Object> handler,
                           int batches, boolean maximum) {
        boolean invoke(IRecipeSlotsView views, boolean commit) {
            try {
                var response = handler.transferRecipe(menu, recipe, views, player, maximum, commit);
                return response == null || response.getType().allowsTransfer;
            } catch (RuntimeException rejected) {
                return false;
            }
        }

        // JEI transfers one set at a time. Only take over when the handler exposes a full slot mapping.
        Outcome fill(List<Choice> choices) {
            var mapping = mappingFor(handler);
            if (mapping == null) return Outcome.DELEGATE;
            List<Slot> grid;
            List<Slot> supply;
            try {
                grid = List.copyOf(mapping.getRecipeSlots(menu, recipe));
                supply = List.copyOf(mapping.getInventorySlots(menu, recipe));
            } catch (RuntimeException unsupported) {
                return Outcome.DELEGATE;
            }
            if (grid.size() < choices.size()) return Outcome.DELEGATE;
            var orders = new ArrayList<Order>();
            var targets = grid.iterator();
            for (var choice : choices) {
                var destination = targets.next();
                var item = choice.item().orElse(null);
                if (item == null) continue;
                long total = (long) batches * Math.max(item.getCount(), 1);
                if (total > Integer.MAX_VALUE) return Outcome.FAILED;
                if (!destination.allowModification(player) || !destination.mayPlace(item)) return Outcome.DELEGATE;
                orders.add(new Order(destination, item, (int) total, IngredientKeys.ingredientKey(item)));
            }
            if (orders.isEmpty()) return Outcome.DELEGATE;
            if (!enough(orders, grid, supply)) return Outcome.FAILED;
            for (var cell : grid) {
                if (cell.hasItem() && !cell.allowModification(player)) return Outcome.FAILED;
            }
            for (var cell : grid) {
                if (cell.hasItem()) click(cell, 0, ClickType.QUICK_MOVE);
            }
            for (var order : orders) {
                if (!deliver(order, supply)) return Outcome.FAILED;
            }
            return Outcome.DONE;
        }

        private boolean enough(List<Order> orders, List<Slot> grid, List<Slot> supply) {
            var missing = new HashMap<String, Long>();
            orders.forEach(order -> missing.merge(order.key, (long) order.quantity, Long::sum));
            for (var group : List.of(supply, grid)) {
                for (var slot : group) {
                    var item = slot.getItem();
                    if (item.isEmpty()) continue;
                    String key = IngredientKeys.ingredientKey(item);
                    missing.computeIfPresent(key, (k, need) -> need <= item.getCount() ? null : need - item.getCount());
                    if (missing.isEmpty()) return true;
                }
            }
            return false;
        }

        private boolean deliver(Order order, List<Slot> supply) {
            int left = order.quantity;
            Slot to = order.destination;
            while (left > 0) {
                var from = supply.stream().filter(Slot::hasItem)
                    .filter(slot -> order.key.equals(IngredientKeys.ingredientKey(slot.getItem())))
                    .findFirst().orElse(null);
                if (from == null) return false;
                int space = to.getMaxStackSize(order.example) - to.getItem().getCount();
                int count = Math.min(Math.min(space, left), from.getItem().getCount());
                if (count < 1 || !move(from, to, count)) return false;
                left -= count;
            }
            return true;
        }

        private void click(Slot slot, int button, ClickType type) {
            Minecraft.getInstance().gameMode.handleInventoryMouseClick(menu.containerId, slot.index, button, type, player);
        }

        private boolean move(Slot from, Slot to, int count) {
            if (Minecraft.getInstance().gameMode == null || !menu.getCarried().isEmpty()) return false;
            int initial = to.getItem().getCount();
            int available = from.getItem().getCount();
            if (available < 1) return false;
            boolean half = available > 1 && (available + 1) / 2 == count;
            click(from, half ? 1 : 0, ClickType.PICKUP);
            var held = menu.getCarried();
            if (held.isEmpty()) return false;
            int placing = Math.min(held.getCount(), count);
            int spare = held.getCount() - placing;
            boolean compatible = !to.hasItem() || ItemStack.isSameItemSameTags(to.getItem(), held);
            boolean bulk = compatible && initial + placing <= to.getMaxStackSize(held)
                && (spare == 0 || (spare < placing && !from.hasItem() && from.mayPlace(held)));
            if (bulk) {
                for (int i = 0; i < spare; ++i) click(from, 1, ClickType.PICKUP);
                if (menu.getCarried().getCount() == placing) click(to, 0, ClickType.PICKUP);
            } else {
                for (int i = 0; i < placing; ++i) click(to, 1, ClickType.PICKUP);
            }
            if (!menu.getCarried().isEmpty()) click(from, 0, ClickType.PICKUP);
            return menu.getCarried().isEmpty() && to.getItem().getCount() >= initial + count;
        }
    }

    private static final ClassValue<Optional<Field>> INFO = new ClassValue<>() {
        @Override protected Optional<Field> computeValue(Class<?> type) {
            if (type == null) return Optional.empty();
            var own = java.util.Arrays.stream(type.getDeclaredFields())
                .filter(f -> IRecipeTransferInfo.class.isAssignableFrom(f.getType()))
                .filter(Field::trySetAccessible).findFirst();
            return own.or(() -> computeValue(type.getSuperclass()));
        }
    };

    @SuppressWarnings("unchecked")
    private static IRecipeTransferInfo<AbstractContainerMenu, Object> mappingFor(Object handler) {
        try {
            if (handler instanceof BasicRecipeTransferHandlerAccessor direct) {
                return (IRecipeTransferInfo<AbstractContainerMenu, Object>) direct.advancedjei$getTransferInfo();
            }
            var member = INFO.get(handler.getClass()).orElse(null);
            return member == null ? null : (IRecipeTransferInfo<AbstractContainerMenu, Object>) member.get(handler);
        } catch (IllegalAccessException | RuntimeException inaccessible) {
            return null;
        }
    }

    private static final class Inputs {
        final IJeiRuntime runtime;
        final Request request;
        final List<String> keys;
        final List<Choice> items = new ArrayList<>();
        List<FluidRecipeIntegration.InventoryFluidContainer> containers;
        boolean hasFluid;

        Inputs(IJeiRuntime runtime, Request request, List<String> keys) {
            this.runtime = runtime;
            this.request = request;
            this.keys = keys;
        }

        IRecipeSlotsView prepare(IRecipeSlotsView layout) {
            var slots = layout.getSlotViews().stream().map(this::adjust).toList();
            return () -> slots;
        }

        private IRecipeSlotView adjust(IRecipeSlotView slot) {
            if (slot.getRole() != RecipeIngredientRole.INPUT) return slot;
            int index = items.size();
            var choice = new Choice(slot, index < keys.size() ? keys.get(index) : "");
            items.add(choice);
            var originals = slot.getAllIngredients().toList();
            var results = new ArrayList<ITypedIngredient<?>>();
            for (var entry : originals) {
                var fluid = FluidRecipeIntegration.fluid(entry);
                hasFluid |= fluid.isPresent();
                var item = entry.getItemStack().orElse(null);
                if (item != null) {
                    long count = (long) request.batches * Math.max(item.getCount(), 1);
                    if (choice.accepts(item) && count <= item.getMaxStackSize()) {
                        append(results, item.copyWithCount((int) count));
                    }
                } else if (fluid.isEmpty()) {
                    results.add(entry);
                } else {
                    if (choice.key.isEmpty() || choice.key.equals(FluidRecipeIntegration.fluidKey(fluid.get()))) {
                        FluidRecipeIntegration.scaled(entry, request.batches, runtime.getIngredientManager())
                            .ifPresent(results::add);
                    }
                    if (choice.key.startsWith("fluid:")) continue;
                    if (containers == null) containers = FluidRecipeIntegration.scanInventoryFluidContainers(request.player);
                    FluidRecipeIntegration.matchingContainers(containers, fluid.get(), request.batches)
                        .stream().filter(choice::accepts).forEach(bucket -> append(results, bucket));
                }
            }
            return new InputView(slot, results.isEmpty() ? originals : List.copyOf(results));
        }

        private void append(List<ITypedIngredient<?>> result, ItemStack item) {
            runtime.getIngredientManager().createTypedIngredient(VanillaTypes.ITEM_STACK, item).ifPresent(result::add);
        }
    }

    private record InputView(IRecipeSlotView original, List<ITypedIngredient<?>> options) implements IRecipeSlotView {
        @Override public Stream<ITypedIngredient<?>> getAllIngredients() { return options.stream(); }
        public List<ITypedIngredient<?>> getAllIngredientsList() { return options; }
        public Stream<ITypedIngredient<?>> getDisplayedIngredients() { return getAllIngredients(); }
        @Override public Optional<ITypedIngredient<?>> getDisplayedIngredient() { return getAllIngredients().findFirst(); }
        public Optional<TagKey<?>> getTagKey() { return Optional.empty(); }
        @Override public RecipeIngredientRole getRole() { return original.getRole(); }
        @Override public Optional<String> getSlotName() { return original.getSlotName(); }
        @Override public void drawHighlight(GuiGraphics gui, int tint) { original.drawHighlight(gui, tint); }
    }
}
