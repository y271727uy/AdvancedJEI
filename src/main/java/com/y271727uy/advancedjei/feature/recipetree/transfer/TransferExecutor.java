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
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandler;
import mezz.jei.api.recipe.transfer.IRecipeTransferManager;
import mezz.jei.api.recipe.transfer.IRecipeTransferInfo;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.common.Internal;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.lang.reflect.Field;
import java.util.stream.Stream;

final class TransferExecutor {
    private static final Map<Class<?>, Optional<Field>> TRANSFER_INFO_FIELDS = new ConcurrentHashMap<>();

    private TransferExecutor() {
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static boolean runTransfer(
        IRecipeLayoutDrawable<?> layout,
        List<String> resolvedInputs,
        int batches,
        boolean maxTransfer
    ) {
        if (layout == null || batches <= 0) {
            return false;
        }
        Minecraft minecraft = Minecraft.getInstance();
        Player player = minecraft.player;
        if (player == null || minecraft.level == null || minecraft.gameMode == null
            || DirectoryRecipePlugin.getJeiRuntime() == null) {
            return false;
        }
        AbstractContainerScreen<?> screen = TransferScreens.containerScreen();
        if (screen == null) {
            return false;
        }
        AbstractContainerMenu menu = screen.getMenu();
        if (player.containerMenu != menu) {
            return false;
        }
        return tryJeiTransfer(menu, layout, resolvedInputs, batches, player, maxTransfer);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static boolean tryJeiTransfer(
        AbstractContainerMenu menu,
        IRecipeLayoutDrawable<?> layout,
        List<String> selectedInputs,
        int batches,
        Player player,
        boolean maxTransfer
    ) {
        IRecipeTransferManager manager = Internal.getJeiRuntime().getRecipeTransferManager();
        Optional<IRecipeTransferHandler<AbstractContainerMenu, Object>> handler = (Optional) manager
            .getRecipeTransferHandler(menu, (IRecipeCategory) layout.getRecipeCategory());
        if (handler.isEmpty()) {
            return false;
        }
        IRecipeSlotsView slots = adjustInputs(
            layout.getRecipeSlotsView(), selectedInputs, batches, player
        );
            IRecipeTransferError validation;
        try {
            validation = handler.get().transferRecipe(
                menu, layout.getRecipe(), slots, player, maxTransfer, false
            );
        } catch (RuntimeException ignored) {
            return false;
        }
        if (validation != null && !validation.getType().allowsTransfer) {
            return false;
        }

        // JEI 15.x has no counted transfer packet. Its handler always moves
        // one set, even when an adjusted ingredient stack contains a larger
        // count. Fill the real recipe slots directly so the configured batch
        // count is honoured for manual transfers.
        if (batches > 1 && !containsFluidInput(layout.getRecipeSlotsView())) {
            Boolean exact = transferExactInputs(
                handler.get(),
                menu,
                layout.getRecipe(),
                layout.getRecipeSlotsView(),
                selectedInputs,
                batches,
                player
            );
            if (exact != null) {
                return exact;
            }
        }

        try {
            IRecipeTransferError error = handler.get().transferRecipe(
                menu, layout.getRecipe(), slots, player, maxTransfer, true
            );
            return error == null || error.getType().allowsTransfer;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Boolean transferExactInputs(
        IRecipeTransferHandler handler,
        AbstractContainerMenu menu,
        Object recipe,
        IRecipeSlotsView slotsView,
        List<String> selectedInputs,
        int batches,
        Player player
    ) {
        TransferSlots transferSlots = findTransferSlots(handler, menu, recipe);
        if (transferSlots == null) {
            return null;
        }

        List<IRecipeSlotView> inputViews = slotsView.getSlotViews().stream()
            .filter(slot -> slot.getRole() == RecipeIngredientRole.INPUT)
            .toList();
        if (inputViews.size() > transferSlots.recipeSlots().size()) {
            return null;
        }

        List<InputRequirement> requirements = new ArrayList<>();
        for (int i = 0; i < inputViews.size(); i++) {
            IRecipeSlotView input = inputViews.get(i);
            Optional<ItemStack> perBatch = selectedInput(input,
                i < selectedInputs.size() ? selectedInputs.get(i) : ""
            );
            if (perBatch.isEmpty()) {
                continue;
            }
            long amount = (long) Math.max(1, perBatch.get().getCount()) * batches;
            if (amount > Integer.MAX_VALUE) {
                return false;
            }
            Slot target = transferSlots.recipeSlots().get(i);
            if (!target.allowModification(player) || !target.mayPlace(perBatch.get())) {
                return null;
            }
            requirements.add(new InputRequirement(
                target,
                perBatch.get(),
                (int) amount
            ));
        }

        if (requirements.isEmpty()) {
            return null;
        }

        if (!hasExactSupply(requirements, transferSlots.inventorySlots(), transferSlots.recipeSlots())) {
            return false;
        }

        // Match JEI's normal transfer behaviour by returning any old recipe
        // inputs to the inventory before placing the requested amount.
        for (Slot slot : transferSlots.recipeSlots()) {
            if (!slot.getItem().isEmpty()) {
                if (!slot.allowModification(player)) {
                    return false;
                }
                Minecraft.getInstance().gameMode.handleInventoryMouseClick(
                    menu.containerId, slot.index, 0, ClickType.QUICK_MOVE, player
                );
            }
        }

        for (InputRequirement requirement : requirements) {
            int remaining = requirement.count();
            String requiredKey = IngredientKeys.ingredientKey(requirement.stack());
            while (remaining > 0) {
                Slot source = null;
                for (Slot candidate : transferSlots.inventorySlots()) {
                    ItemStack stack = candidate.getItem();
                    if (!stack.isEmpty() && IngredientKeys.ingredientKey(stack).equals(requiredKey)) {
                        source = candidate;
                        break;
                    }
                }
                if (source == null) {
                    return false;
                }
                int capacity = requirement.target().getMaxStackSize(requirement.stack())
                    - requirement.target().getItem().getCount();
                int move = Math.min(remaining, Math.min(source.getItem().getCount(), capacity));
                if (move <= 0 || !moveItems(menu, player, source, requirement.target(), move)) {
                    return false;
                }
                remaining -= move;
            }
        }
        return true;
    }

    static Optional<ItemStack> selectedInput(
        IRecipeSlotView slot,
        String resolvedKey
    ) {
        return slot.getItemStacks()
            .filter(stack -> !stack.isEmpty())
            .filter(stack -> resolvedKey.isEmpty() || IngredientKeys.ingredientKey(stack).equals(resolvedKey))
            .findFirst()
            .map(ItemStack::copy);
    }

    private static boolean hasExactSupply(
        List<InputRequirement> requirements,
        List<Slot> inventorySlots,
        List<Slot> recipeSlots
    ) {
        java.util.Map<String, Long> available = new HashMap<>();
        Stream.concat(inventorySlots.stream(), recipeSlots.stream())
            .map(Slot::getItem)
            .filter(stack -> !stack.isEmpty())
            .forEach(stack -> available.merge(
                IngredientKeys.ingredientKey(stack),
                (long) stack.getCount(),
                Long::sum
            ));
        for (InputRequirement requirement : requirements) {
            String key = IngredientKeys.ingredientKey(requirement.stack());
            long count = available.getOrDefault(key, 0L);
            if (count < requirement.count()) {
                return false;
            }
            available.put(key, count - requirement.count());
        }
        return true;
    }

    private static boolean moveItems(
        AbstractContainerMenu menu,
        Player player,
        Slot source,
        Slot target,
        int count
    ) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.gameMode == null || !menu.getCarried().isEmpty()) {
            return false;
        }
        ItemStack sourceStack = source.getItem();
        if (sourceStack.isEmpty()) {
            return false;
        }
        int beforeTarget = target.getItem().getCount();
        int sourceCount = sourceStack.getCount();
        // Right-clicking a slot with an empty cursor picks up ceil(count / 2) in a single click.
        boolean pickHalf = sourceCount > 1 && count == (sourceCount + 1) / 2;
        minecraft.gameMode.handleInventoryMouseClick(
            menu.containerId, source.index, pickHalf ? 1 : 0, ClickType.PICKUP, player
        );
        ItemStack carried = menu.getCarried();
        if (carried.isEmpty()) {
            return false;
        }

        int carriedCount = carried.getCount();
        int placed = Math.min(count, carriedCount);
        ItemStack targetStack = target.getItem();
        boolean canMergeAll = (targetStack.isEmpty() || ItemStack.isSameItemSameTags(targetStack, carried))
            && targetStack.getCount() + placed <= target.getMaxStackSize(carried);
        if (canMergeAll && placed == carriedCount) {
            minecraft.gameMode.handleInventoryMouseClick(menu.containerId, target.index, 0, ClickType.PICKUP, player);
        } else {
            int excess = carriedCount - placed;
            if (canMergeAll && excess > 0 && excess < placed
                && source.getItem().isEmpty() && source.mayPlace(carried)) {
                for (int i = 0; i < excess; i++) {
                    minecraft.gameMode.handleInventoryMouseClick(menu.containerId, source.index, 1, ClickType.PICKUP, player);
                }
                if (menu.getCarried().getCount() == placed) {
                    minecraft.gameMode.handleInventoryMouseClick(menu.containerId, target.index, 0, ClickType.PICKUP, player);
                } else {
                    if (!menu.getCarried().isEmpty()) {
                        minecraft.gameMode.handleInventoryMouseClick(menu.containerId, source.index, 0, ClickType.PICKUP, player);
                    }
                    return false;
                }
            } else {
                for (int i = 0; i < placed; i++) {
                    minecraft.gameMode.handleInventoryMouseClick(menu.containerId, target.index, 1, ClickType.PICKUP, player);
                }
                if (!menu.getCarried().isEmpty()) {
                    minecraft.gameMode.handleInventoryMouseClick(menu.containerId, source.index, 0, ClickType.PICKUP, player);
                }
            }
        }
        return menu.getCarried().isEmpty() && target.getItem().getCount() >= beforeTarget + placed;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static TransferSlots findTransferSlots(
        IRecipeTransferHandler handler,
        AbstractContainerMenu menu,
        Object recipe
    ) {
        if (handler instanceof BasicRecipeTransferHandlerAccessor accessor) {
            try {
                IRecipeTransferInfo info = accessor.jeiPlusPlus$getTransferInfo();
                return new TransferSlots(
                    List.copyOf(info.getRecipeSlots(menu, recipe)),
                    List.copyOf(info.getInventorySlots(menu, recipe))
                );
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        Field field = TRANSFER_INFO_FIELDS.computeIfAbsent(
            handler.getClass(),
            TransferExecutor::resolveTransferInfoField
        ).orElse(null);
        if (field == null) {
            return null;
        }
        try {
            IRecipeTransferInfo info = (IRecipeTransferInfo) field.get(handler);
            if (info == null) {
                return null;
            }
            return new TransferSlots(
                List.copyOf(info.getRecipeSlots(menu, recipe)),
                List.copyOf(info.getInventorySlots(menu, recipe))
            );
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static Optional<Field> resolveTransferInfoField(Class<?> handlerClass) {
        for (Class<?> type = handlerClass; type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (IRecipeTransferInfo.class.isAssignableFrom(field.getType()) && field.trySetAccessible()) {
                    return Optional.of(field);
                }
            }
        }
        return Optional.empty();
    }

    private static IRecipeSlotsView adjustInputs(
        IRecipeSlotsView original,
        List<String> resolvedInputs,
        int batches,
        Player player
    ) {
        List<IRecipeSlotView> slotViews = original.getSlotViews();
        List<IRecipeSlotView> adjusted = new ArrayList<>(slotViews.size());
        FluidContainerCache fluidContainers = new FluidContainerCache();
        int inputIndex = 0;
        for (IRecipeSlotView slot : slotViews) {
            if (slot.getRole() == RecipeIngredientRole.INPUT) {
                String selected = inputIndex < resolvedInputs.size() ? resolvedInputs.get(inputIndex) : "";
                adjusted.add(new AdjustedSlot(slot, selected, batches, player, fluidContainers));
                inputIndex++;
            } else {
                adjusted.add(slot);
            }
        }
        List<IRecipeSlotView> immutable = List.copyOf(adjusted);
        return () -> immutable;
    }

    private static final class FluidContainerCache {
        private List<FluidRecipeIntegration.InventoryFluidContainer> containers;

        private List<FluidRecipeIntegration.InventoryFluidContainer> get(Player player) {
            if (containers == null) {
                containers = FluidRecipeIntegration.scanInventoryFluidContainers(player);
            }
            return containers;
        }
    }

    private static boolean containsFluidInput(IRecipeSlotsView slots) {
        return slots.getSlotViews().stream()
            .filter(slot -> slot.getRole() == RecipeIngredientRole.INPUT)
            .flatMap(IRecipeSlotView::getAllIngredients)
            .anyMatch(ingredient -> FluidRecipeIntegration.fluid(ingredient).isPresent());
    }

    record TransferSlots(List<Slot> recipeSlots, List<Slot> inventorySlots) {
    }

    record InputRequirement(Slot target, ItemStack stack, int count) {
    }

    static final class AdjustedSlot implements IRecipeSlotView {
        private final IRecipeSlotView delegate;
        private final List<ITypedIngredient<?>> ingredients;

        private AdjustedSlot(
            IRecipeSlotView delegate,
            String selectedKey,
            int batches,
            Player player,
            FluidContainerCache fluidContainersCache
        ) {
            this.delegate = delegate;
            IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
            List<ITypedIngredient<?>> adjusted = new ArrayList<>();
            boolean wantsFluidOnly = !selectedKey.isEmpty() && selectedKey.startsWith("fluid:");
            if (runtime != null) {
                delegate.getAllIngredients().forEach(ingredient -> {
                    Optional<ItemStack> itemStack = ingredient.getItemStack();
                    if (itemStack.isEmpty()) {
                        // Preserve FluidStack ingredients for custom tank
                        // handlers and add matching filled containers for
                        // handlers that expose an item input slot instead.
                        Optional<net.minecraftforge.fluids.FluidStack> fluid =
                            FluidRecipeIntegration.fluid(ingredient);
                        if (fluid.isPresent()) {
                            String fluidKey = FluidRecipeIntegration.fluidKey(fluid.get());
                            if (selectedKey.isEmpty() || selectedKey.equals(fluidKey)) {
                                FluidRecipeIntegration.scaled(ingredient, batches, runtime.getIngredientManager())
                                    .ifPresent(adjusted::add);
                            }
                            if (!wantsFluidOnly) {
                                for (ItemStack container : FluidRecipeIntegration.matchingContainers(
                                    fluidContainersCache.get(player), fluid.get(), batches
                                )) {
                                    if (selectedKey.isEmpty()
                                        || IngredientKeys.ingredientKey(container).equals(selectedKey)) {
                                        runtime.getIngredientManager()
                                            .createTypedIngredient(VanillaTypes.ITEM_STACK, container)
                                            .ifPresent(adjusted::add);
                                    }
                                }
                            }
                        } else {
                            adjusted.add(ingredient);
                        }
                        return;
                    }
                    ItemStack stack = itemStack.get();
                    if (!selectedKey.isEmpty() && !IngredientKeys.ingredientKey(stack).equals(selectedKey)) {
                        return;
                    }
                    ItemStack scaled = stack.copy();
                    long count = (long) Math.max(1, stack.getCount()) * batches;
                    if (count > stack.getMaxStackSize()) {
                        return;
                    }
                    scaled.setCount((int) count);
                    runtime.getIngredientManager()
                        .createTypedIngredient(VanillaTypes.ITEM_STACK, scaled)
                        .ifPresent(adjusted::add);
                });
            }
            this.ingredients = adjusted.isEmpty()
                ? delegate.getAllIngredients().toList()
                : List.copyOf(adjusted);
        }

        @Override
        public Stream<ITypedIngredient<?>> getAllIngredients() {
            return ingredients.stream();
        }

        /** Required by JEI 15.48; harmless as an extra method on older JEI. */
        public List<ITypedIngredient<?>> getAllIngredientsList() {
            return ingredients;
        }

        @Override
        public Optional<ITypedIngredient<?>> getDisplayedIngredient() {
            return ingredients.stream().findFirst();
        }

        /** Added as an abstract method by JEI 15.58; harmless on older JEI. */
        public Stream<ITypedIngredient<?>> getDisplayedIngredients() {
            return ingredients.stream();
        }

        /** Added as an abstract method by JEI 15.58. */
        public Optional<TagKey<?>> getTagKey() {
            return Optional.empty();
        }

        @Override public RecipeIngredientRole getRole() { return delegate.getRole(); }
        @Override public void drawHighlight(GuiGraphics graphics, int color) { delegate.drawHighlight(graphics, color); }
        @Override public Optional<String> getSlotName() { return delegate.getSlotName(); }
    }
}
