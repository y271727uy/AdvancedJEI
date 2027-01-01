package com.y271727uy.advancedjei.api.autocraft;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import org.jetbrains.annotations.Nullable;
import java.util.Collection;
import java.util.List;

/**
 * Adapter that lets an external mod's container menu and recipes participate in
 * AdvancedJEI's server-authoritative automatic crafting.
 * <p>
 * Register instances via {@link RegisterAutoCraftEvent#registerStation(AutoCraftStation)}
 * on your mod event bus during common setup.
 *
 * @param <M> The {@link AbstractContainerMenu} type handled by this station.
 */
public interface AutoCraftStation<M extends AbstractContainerMenu> {
    /**
     * Base menu class handled by this station. Used as a fast pre-filter before {@link #supportsMenu}.
     */
    Class<M> menuClass();

    /**
     * Returns whether {@code menu} is supported by this station.
     * Called on both client (to allow submitting a task) and server (to plan and execute).
     */
    default boolean supportsMenu(M menu) {
        return true;
    }

    /**
     * Returns whether {@code menu}'s input or output slots are currently occupied.
     * Used on the client for fast feedback before sending a request; server execution
     * should still verify slot availability authoritatively.
     */
    default boolean isOccupied(M menu) {
        return false;
    }

    /**
     * Recipe types that should be indexed on the server so multi-step recursive crafting
     * can discover intermediate recipes for this station.
     */
    Collection<RecipeType<?>> recipeTypes();

    /**
     * Returns whether {@code recipe} can be crafted in {@code menu}.
     */
    boolean supportsRecipe(M menu, Recipe<?> recipe);

    /**
     * Returns whether {@code recipe} should be indexed by output as an intermediate producer.
     * Override to exclude recipes whose {@link Recipe#getResultItem} is a placeholder
     * (for example, armor trim recipes).
     */
    default boolean isIndexable(Recipe<?> recipe) {
        return !recipe.isSpecial();
    }

    /**
     * Returns the ordered list of {@link Ingredient} slots for {@code recipe}, matching the
     * order of JEI's input slots (empty ingredients are skipped automatically when matching hints).
     * Defaults to {@link Recipe#getIngredients()}.
     */
    default List<Ingredient> ingredients(Recipe<?> recipe) {
        return recipe.getIngredients();
    }

    /**
     * Returns whether {@code recipe} has deterministic, remainder-free semantics suitable for
     * AdvancedJEI's whole-order bulk planner (large orders and loop planning).
     * Defaults to {@code false} for safety; opt in for plain, deterministic recipes.
     */
    default boolean isBulkPlannable(Recipe<?> recipe) {
        return false;
    }

    /**
     * Simulates a single craft of {@code recipe} using {@code inputs} (matching the non-empty
     * entries of {@link #ingredients(Recipe)}) without mutating player inventory or the menu.
     *
     * @return simulation result, or {@code null} if {@code inputs} do not match {@code recipe}.
     */
    @Nullable
    AutoCraftSimulation simulate(ServerPlayer player, M menu, Recipe<?> recipe, List<ItemStack> inputs);

    /**
     * Creates a server-side executor for a crafting task running on {@code menu}.
     * Instant stations may return a shared stateless instance; timed machines should
     * return a fresh stateful executor.
     */
    AutoCraftExecutor<M> createExecutor(M menu);
}
