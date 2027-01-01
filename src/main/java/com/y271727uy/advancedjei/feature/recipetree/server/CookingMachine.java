package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.api.autocraft.AutoCraftContext;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftExecutor;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftOperation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftSimulation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStepResult;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStopReason;
import com.y271727uy.advancedjei.mixin.crafting.FurnaceMenuAccessor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.FurnaceResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import org.jetbrains.annotations.Nullable;
import java.util.Collection;
import java.util.List;

// Timed machines run their own processing, fuel consumption and XP logic.
final class CookingMachine implements AutoCraftStation<AbstractFurnaceMenu> {
    static final CookingMachine STATION = new CookingMachine();

    private CookingMachine() {}

    @Override
    public Class<AbstractFurnaceMenu> menuClass() {
        return AbstractFurnaceMenu.class;
    }

    @Override
    public boolean supportsMenu(AbstractFurnaceMenu menu) {
        return menu instanceof FurnaceMenuAccessor
            && menu.slots.size() >= 3
            && menu.getSlot(2) instanceof FurnaceResultSlot
            && menu.getSlot(0).container == menu.getSlot(2).container;
    }

    @Override
    public Collection<RecipeType<?>> recipeTypes() {
        return List.of(RecipeType.SMELTING, RecipeType.BLASTING, RecipeType.SMOKING, RecipeType.CAMPFIRE_COOKING);
    }

    @Override
    public boolean supportsRecipe(AbstractFurnaceMenu menu, Recipe<?> recipe) {
        return recipe instanceof AbstractCookingRecipe cooking
            && menu instanceof FurnaceMenuAccessor furnace
            && furnace.advancedjei$getRecipeType() == cooking.getType()
            && cooking.getIngredients().size() == 1;
    }

    @Override
    public boolean isIndexable(Recipe<?> recipe) {
        return recipe instanceof AbstractCookingRecipe && !recipe.isSpecial();
    }

    @Override
    public boolean isBulkPlannable(Recipe<?> recipe) {
        return recipe instanceof AbstractCookingRecipe && !recipe.isSpecial();
    }

    @Override
    public @Nullable AutoCraftSimulation simulate(ServerPlayer player, AbstractFurnaceMenu menu, Recipe<?> recipe, List<ItemStack> inputs) {
        if (!(recipe instanceof AbstractCookingRecipe cooking) || inputs.size() != 1) return null;
        var level = player.serverLevel();
        var container = new SimpleContainer(inputs.get(0).copy());
        if (!cooking.matches(container, level)) return null;
        ItemStack output = cooking.assemble(container, level.registryAccess());
        if (output.isEmpty()) return null;
        return AutoCraftSimulation.simple(output, false, !inputs.get(0).isDamageableItem());
    }

    @Override
    public AutoCraftExecutor<AbstractFurnaceMenu> createExecutor(AbstractFurnaceMenu menu) {
        return new Executor();
    }

    private static final class Executor implements AutoCraftExecutor<AbstractFurnaceMenu> {
        private int waiting;

        @Override
        public AutoCraftStepResult execute(AutoCraftContext context, AbstractFurnaceMenu menu, AutoCraftOperation op, int count) {
            if (!(op.recipe() instanceof AbstractCookingRecipe recipe) || !STATION.supportsRecipe(menu, recipe)) {
                return AutoCraftStepResult.stop(AutoCraftStopReason.UNSUPPORTED);
            }
            Slot input = menu.getSlot(0);
            Slot result = menu.getSlot(2);
            ItemStack wanted = op.input(0);
            if (!input.isActive() || !result.isActive()) return AutoCraftStepResult.stop(AutoCraftStopReason.UNSUPPORTED);
            if (waiting == 0) {
                if (input.hasItem() || result.hasItem()) return AutoCraftStepResult.stop(AutoCraftStopReason.OCCUPIED);
                if (!input.mayPlace(wanted)) return AutoCraftStepResult.stop(AutoCraftStopReason.UNSUPPORTED);
                var level = context.level();
                var probe = new SimpleContainer(wanted.copy());
                if (level.getRecipeManager().getRecipeFor(
                    ((FurnaceMenuAccessor) menu).advancedjei$getRecipeType(), probe, level)
                    .filter(match -> match.getId().equals(recipe.getId())).isEmpty()) {
                    return AutoCraftStepResult.stop(AutoCraftStopReason.RECIPE_MISMATCH);
                }
                if (!context.fits(op.output())) return AutoCraftStepResult.stop(AutoCraftStopReason.NO_SPACE);
                if (!context.insertOne(input, wanted)) return AutoCraftStepResult.stop(AutoCraftStopReason.INVENTORY_CHANGED);
                waiting = 1;
                return AutoCraftStepResult.pending();
            }
            if (++waiting > Math.max(1200, Math.min(12000L, 4L * recipe.getCookingTime()))) {
                return AutoCraftStepResult.stop(AutoCraftStopReason.MACHINE_TIMEOUT);
            }
            if (!result.hasItem()) {
                return ItemStack.matches(input.getItem(), wanted)
                    ? AutoCraftStepResult.pending()
                    : AutoCraftStepResult.stop(AutoCraftStopReason.OCCUPIED);
            }
            if (input.hasItem() || !ItemStack.matches(result.getItem(), op.output())) {
                return AutoCraftStepResult.stop(AutoCraftStopReason.OCCUPIED);
            }
            waiting = 0;
            return context.takeResult(result, op.output());
        }
    }
}
