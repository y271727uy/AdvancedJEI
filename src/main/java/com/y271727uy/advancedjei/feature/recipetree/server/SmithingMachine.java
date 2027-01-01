package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.api.autocraft.AutoCraftContext;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftExecutor;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftOperation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftSimulation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStepResult;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStopReason;
import com.y271727uy.advancedjei.mixin.crafting.SmithingTransformRecipeAccessor;
import com.y271727uy.advancedjei.mixin.crafting.SmithingTrimRecipeAccessor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.SmithingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import org.jetbrains.annotations.Nullable;
import java.util.Collection;
import java.util.List;

public final class SmithingMachine implements AutoCraftStation<SmithingMenu> {
    static final SmithingMachine STATION = new SmithingMachine();

    private static final AutoCraftExecutor<SmithingMenu> EXECUTOR = new AutoCraftExecutor<>() {
        @Override
        public int maxBatchSize(AutoCraftContext context, SmithingMenu menu, AutoCraftOperation op) {
            if (!op.batchable() || op.inputCount() == 0 || !ordinary(menu)
                || !(op.recipe() instanceof SmithingRecipe recipe)) return 1;
            var ingredients = ingredients(recipe);
            int limit = CraftBatch.MAX_SIZE;
            int choice = 0;
            ItemStack output = op.output();
            for (int i = 0; i < ingredients.size() && limit > 1; i++) {
                if (ingredients.get(i).isEmpty()) continue;
                ItemStack input = op.input(choice++);
                limit = Math.min(limit, menu.getSlot(i).getMaxStackSize(input));
                if (input.isDamageableItem() || ItemStack.isSameItemSameTags(input, output)) return 1;
            }
            return context.batchSize(limit);
        }

        @Override
        public AutoCraftStepResult execute(AutoCraftContext context, SmithingMenu menu, AutoCraftOperation op, int count) {
            if (!(op.recipe() instanceof SmithingRecipe recipe) || !STATION.supportsRecipe(menu, recipe)) {
                return AutoCraftStepResult.stop(AutoCraftStopReason.UNSUPPORTED);
            }
            Slot[] inputs = {
                menu.getSlot(SmithingMenu.TEMPLATE_SLOT),
                menu.getSlot(SmithingMenu.BASE_SLOT),
                menu.getSlot(SmithingMenu.ADDITIONAL_SLOT)
            };
            Slot result = menu.getSlot(SmithingMenu.RESULT_SLOT);
            if (!result.isActive()) return AutoCraftStepResult.stop(AutoCraftStopReason.UNSUPPORTED);
            for (Slot slot : inputs) {
                if (!slot.isActive()) return AutoCraftStepResult.stop(AutoCraftStopReason.UNSUPPORTED);
                if (slot.hasItem()) return AutoCraftStepResult.stop(AutoCraftStopReason.OCCUPIED);
            }
            if (result.hasItem()) return AutoCraftStepResult.stop(AutoCraftStopReason.OCCUPIED);
            var ingredients = ingredients(recipe);
            var player = context.player();
            try {
                int choice = 0;
                for (int i = 0; i < ingredients.size(); i++) {
                    var ingredient = ingredients.get(i);
                    if (ingredient.isEmpty()) continue;
                    ItemStack wanted = op.input(choice++);
                    Slot target = inputs[i];
                    if (!target.mayPickup(player) || !ingredient.test(wanted)) {
                        return AutoCraftStepResult.stop(AutoCraftStopReason.RECIPE_MISMATCH);
                    }
                    if (!context.insert(target, wanted, count)) {
                        return AutoCraftStepResult.stop(AutoCraftStopReason.INVENTORY_CHANGED);
                    }
                }
                if (!(result.container instanceof ResultContainer results)) {
                    return AutoCraftStepResult.stop(AutoCraftStopReason.UNSUPPORTED);
                }
                Recipe<?> used = results.getRecipeUsed();
                if (!result.hasItem() || !result.mayPickup(player) || used == null || !used.getId().equals(recipe.getId())) {
                    return AutoCraftStepResult.stop(AutoCraftStopReason.RECIPE_MISMATCH);
                }
                if (count == 1) return context.takeResult(result, op.output());

                int total = count * op.output().getCount();
                if (!ItemStack.matches(result.getItem(), op.output())) {
                    return AutoCraftStepResult.stop(AutoCraftStopReason.RECIPE_MISMATCH);
                }
                if (!menu.getCarried().isEmpty()) return AutoCraftStepResult.stop(AutoCraftStopReason.CURSOR);
                if (context.capacity(op.output()) < total) return AutoCraftStepResult.stop(AutoCraftStopReason.NO_SPACE);
                menu.clicked(result.index, 0, ClickType.QUICK_MOVE, player);
                for (Slot slot : inputs) if (slot.hasItem()) return AutoCraftStepResult.stop(AutoCraftStopReason.RECIPE_MISMATCH);
                return !result.hasItem() && menu.getCarried().isEmpty()
                    ? AutoCraftStepResult.produced(total)
                    : AutoCraftStepResult.stop(AutoCraftStopReason.RECIPE_MISMATCH);
            } finally {
                for (Slot slot : inputs) context.returnSlot(slot);
            }
        }
    };

    private SmithingMachine() {}

    @Override
    public Class<SmithingMenu> menuClass() {
        return SmithingMenu.class;
    }

    @Override
    public boolean supportsMenu(SmithingMenu menu) {
        if (menu.slots.size() < 4 || menu.getResultSlot() != SmithingMenu.RESULT_SLOT) return false;
        var inputContainer = menu.getSlot(SmithingMenu.TEMPLATE_SLOT).container;
        var resultContainer = menu.getSlot(SmithingMenu.RESULT_SLOT).container;
        return resultContainer instanceof ResultContainer
            && inputContainer != resultContainer
            && menu.getSlot(SmithingMenu.BASE_SLOT).container == inputContainer
            && menu.getSlot(SmithingMenu.ADDITIONAL_SLOT).container == inputContainer;
    }

    @Override
    public boolean isOccupied(SmithingMenu menu) {
        return menu.getSlot(SmithingMenu.TEMPLATE_SLOT).hasItem()
            || menu.getSlot(SmithingMenu.BASE_SLOT).hasItem()
            || menu.getSlot(SmithingMenu.ADDITIONAL_SLOT).hasItem()
            || menu.getSlot(SmithingMenu.RESULT_SLOT).hasItem();
    }

    @Override
    public Collection<RecipeType<?>> recipeTypes() {
        return List.of(RecipeType.SMITHING);
    }

    @Override
    public boolean supportsRecipe(SmithingMenu menu, Recipe<?> recipe) {
        if (!(recipe instanceof SmithingRecipe smithing)) return false;
        var ingredients = ingredients(smithing);
        if (ingredients.size() != 3) return false;
        for (var ingredient : ingredients) {
            if (!ingredient.isEmpty()) return true;
        }
        return false;
    }

    @Override
    public boolean isIndexable(Recipe<?> recipe) {
        return recipe instanceof SmithingTransformRecipe && !recipe.isSpecial();
    }

    @Override
    public List<Ingredient> ingredients(Recipe<?> recipe) {
        return recipe instanceof SmithingRecipe smithing ? ingredients(smithing) : recipe.getIngredients();
    }

    @Override
    public boolean isBulkPlannable(Recipe<?> recipe) {
        return recipe.getClass() == SmithingTransformRecipe.class && !recipe.isSpecial();
    }

    @Override
    public @Nullable AutoCraftSimulation simulate(ServerPlayer player, SmithingMenu menu, Recipe<?> recipe, List<ItemStack> inputs) {
        if (!(recipe instanceof SmithingRecipe smithing)) return null;
        var ingredients = ingredients(smithing);
        var container = new SimpleContainer(3);
        int input = 0;
        for (int i = 0; i < ingredients.size(); i++) {
            if (ingredients.get(i).isEmpty()) continue;
            if (input >= inputs.size()) return null;
            container.setItem(i, inputs.get(input++).copy());
        }
        if (input != inputs.size()) return null;
        var level = player.serverLevel();
        if (!smithing.matches(container, level)) return null;
        ItemStack output = smithing.assemble(container, level.registryAccess());
        if (output.isEmpty()) return null;
        boolean plainTransform = smithing.getClass() == SmithingTransformRecipe.class
            && !container.getItem(SmithingMenu.BASE_SLOT).hasTag();
        if (plainTransform) {
            for (ItemStack used : inputs) {
                if (used.isDamageableItem()) {
                    plainTransform = false;
                    break;
                }
            }
        }
        return AutoCraftSimulation.simple(output, plainTransform, plainTransform);
    }

    @Override
    public AutoCraftExecutor<SmithingMenu> createExecutor(SmithingMenu menu) {
        return EXECUTOR;
    }

    static List<Ingredient> ingredients(SmithingRecipe recipe) {
        if (recipe instanceof SmithingTransformRecipeAccessor transform) {
            return List.of(transform.advancedjei$getTemplate(), transform.advancedjei$getBase(), transform.advancedjei$getAddition());
        }
        if (recipe instanceof SmithingTrimRecipeAccessor trim) {
            return List.of(trim.advancedjei$getTemplate(), trim.advancedjei$getBase(), trim.advancedjei$getAddition());
        }
        var ingredients = recipe.getIngredients();
        return ingredients.size() == 3 ? ingredients : List.of();
    }

    public static boolean supports(@Nullable AbstractContainerMenu menu) {
        return menu instanceof SmithingMenu smithing && STATION.supportsMenu(smithing);
    }

    public static boolean occupied(@Nullable AbstractContainerMenu menu) {
        return menu instanceof SmithingMenu smithing && STATION.supportsMenu(smithing) && STATION.isOccupied(smithing);
    }

    static boolean ordinary(@Nullable AbstractContainerMenu menu) {
        return menu != null && menu.getClass() == SmithingMenu.class;
    }
}
