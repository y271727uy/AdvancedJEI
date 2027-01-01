package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.api.autocraft.AutoCraftContext;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftExecutor;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftOperation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftSimulation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStepResult;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStopReason;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import org.jetbrains.annotations.Nullable;
import java.util.Collection;
import java.util.List;

public final class StonecutterMachine implements AutoCraftStation<StonecutterMenu> {
    static final StonecutterMachine STATION = new StonecutterMachine();

    private static final AutoCraftExecutor<StonecutterMenu> EXECUTOR = new AutoCraftExecutor<>() {
        @Override
        public int maxBatchSize(AutoCraftContext context, StonecutterMenu menu, AutoCraftOperation op) {
            if (!op.batchable() || op.inputCount() == 0 || !ordinary(menu)) return 1;
            ItemStack input = op.input(0);
            if (input.isDamageableItem() || ItemStack.isSameItemSameTags(input, op.output())) return 1;
            return context.batchSize(menu.getSlot(StonecutterMenu.INPUT_SLOT).getMaxStackSize(input));
        }

        @Override
        public AutoCraftStepResult execute(AutoCraftContext context, StonecutterMenu menu, AutoCraftOperation op, int count) {
            if (!(op.recipe() instanceof StonecutterRecipe recipe) || !STATION.supportsRecipe(menu, recipe)) {
                return AutoCraftStepResult.stop(AutoCraftStopReason.UNSUPPORTED);
            }
            Slot input = menu.getSlot(StonecutterMenu.INPUT_SLOT);
            Slot result = menu.getSlot(StonecutterMenu.RESULT_SLOT);
            if (!input.isActive() || !result.isActive()) return AutoCraftStepResult.stop(AutoCraftStopReason.UNSUPPORTED);
            if (input.hasItem() || result.hasItem()) return AutoCraftStepResult.stop(AutoCraftStopReason.OCCUPIED);
            ItemStack wanted = op.input(0);
            var player = context.player();
            if (!input.mayPickup(player) || !recipe.getIngredients().get(0).test(wanted)) {
                return AutoCraftStepResult.stop(AutoCraftStopReason.RECIPE_MISMATCH);
            }
            try {
                if (!context.insert(input, wanted, count)) {
                    return AutoCraftStepResult.stop(AutoCraftStopReason.INVENTORY_CHANGED);
                }
                int recipeIndex = -1;
                var recipes = menu.getRecipes();
                for (int i = 0; i < recipes.size(); i++) {
                    if (recipes.get(i).getId().equals(recipe.getId())) {
                        recipeIndex = i;
                        break;
                    }
                }
                if (recipeIndex < 0 || !menu.clickMenuButton(player, recipeIndex)) {
                    return AutoCraftStepResult.stop(AutoCraftStopReason.RECIPE_MISMATCH);
                }
                if (!(result.container instanceof ResultContainer results)) {
                    return AutoCraftStepResult.stop(AutoCraftStopReason.UNSUPPORTED);
                }
                Recipe<?> used = results.getRecipeUsed();
                if (!result.hasItem() || used == null || !used.getId().equals(recipe.getId())) {
                    return AutoCraftStepResult.stop(AutoCraftStopReason.RECIPE_MISMATCH);
                }
                if (count == 1) return context.takeResult(result, op.output());

                int total = count * op.output().getCount();
                if (!result.mayPickup(player) || !ItemStack.matches(result.getItem(), op.output())) {
                    return AutoCraftStepResult.stop(AutoCraftStopReason.RECIPE_MISMATCH);
                }
                if (!menu.getCarried().isEmpty()) return AutoCraftStepResult.stop(AutoCraftStopReason.CURSOR);
                if (context.capacity(op.output()) < total) return AutoCraftStepResult.stop(AutoCraftStopReason.NO_SPACE);
                menu.clicked(result.index, 0, ClickType.QUICK_MOVE, player);
                return !input.hasItem() && !result.hasItem() && menu.getCarried().isEmpty()
                    ? AutoCraftStepResult.produced(total)
                    : AutoCraftStepResult.stop(AutoCraftStopReason.RECIPE_MISMATCH);
            } finally {
                context.returnSlot(input);
            }
        }
    };

    private StonecutterMachine() {}

    @Override
    public Class<StonecutterMenu> menuClass() {
        return StonecutterMenu.class;
    }

    @Override
    public boolean supportsMenu(StonecutterMenu menu) {
        return menu.slots.size() >= 2
            && menu.getSlot(StonecutterMenu.INPUT_SLOT).container == menu.container
            && menu.getSlot(StonecutterMenu.RESULT_SLOT).container instanceof ResultContainer;
    }

    @Override
    public boolean isOccupied(StonecutterMenu menu) {
        return menu.getSlot(StonecutterMenu.INPUT_SLOT).hasItem()
            || menu.getSlot(StonecutterMenu.RESULT_SLOT).hasItem();
    }

    @Override
    public Collection<RecipeType<?>> recipeTypes() {
        return List.of(RecipeType.STONECUTTING);
    }

    @Override
    public boolean supportsRecipe(StonecutterMenu menu, Recipe<?> recipe) {
        return recipe instanceof StonecutterRecipe stonecutting
            && stonecutting.getIngredients().size() == 1
            && !stonecutting.getIngredients().get(0).isEmpty();
    }

    @Override
    public boolean isIndexable(Recipe<?> recipe) {
        return recipe instanceof StonecutterRecipe && !recipe.isSpecial();
    }

    @Override
    public boolean isBulkPlannable(Recipe<?> recipe) {
        return recipe.getClass() == StonecutterRecipe.class && !recipe.isSpecial();
    }

    @Override
    public @Nullable AutoCraftSimulation simulate(ServerPlayer player, StonecutterMenu menu, Recipe<?> recipe, List<ItemStack> inputs) {
        if (!(recipe instanceof StonecutterRecipe stonecutting) || inputs.size() != 1) return null;
        var level = player.serverLevel();
        var container = new SimpleContainer(inputs.get(0).copy());
        if (!stonecutting.matches(container, level)) return null;
        ItemStack output = stonecutting.assemble(container, level.registryAccess());
        if (output.isEmpty()) return null;
        boolean batchable = stonecutting.getClass() == StonecutterRecipe.class && !inputs.get(0).isDamageableItem();
        return AutoCraftSimulation.simple(output, batchable, batchable);
    }

    @Override
    public AutoCraftExecutor<StonecutterMenu> createExecutor(StonecutterMenu menu) {
        return EXECUTOR;
    }

    public static boolean supports(@Nullable AbstractContainerMenu menu) {
        return menu instanceof StonecutterMenu stonecutter && STATION.supportsMenu(stonecutter);
    }

    public static boolean occupied(@Nullable AbstractContainerMenu menu) {
        return menu instanceof StonecutterMenu stonecutter && STATION.supportsMenu(stonecutter) && STATION.isOccupied(stonecutter);
    }

    static boolean ordinary(@Nullable AbstractContainerMenu menu) {
        return menu != null && menu.getClass() == StonecutterMenu.class;
    }
}
