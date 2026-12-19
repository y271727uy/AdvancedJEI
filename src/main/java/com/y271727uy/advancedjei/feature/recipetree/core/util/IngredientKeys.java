package com.y271727uy.advancedjei.feature.recipetree.core.util;

import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import java.util.Optional;

public final class IngredientKeys {
    private static IJeiRuntime cachedRuntime;
    private static IIngredientHelper<ItemStack> cachedItemHelper;

    private IngredientKeys() {
    }

    public static void clear() {
        cachedRuntime = null;
        cachedItemHelper = null;
    }

    private static IIngredientHelper<ItemStack> itemHelper(IJeiRuntime runtime) {
        if (cachedRuntime == runtime && cachedItemHelper != null) {
            return cachedItemHelper;
        }
        IIngredientHelper<ItemStack> helper = runtime.getIngredientManager()
            .getIngredientHelper(VanillaTypes.ITEM_STACK);
        cachedRuntime = runtime;
        cachedItemHelper = helper;
        return helper;
    }

    public static String ingredientKey(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "minecraft:air";
        }
        Optional<String> fluidKey = FluidRecipeIntegration.fluidKey(stack);
        if (fluidKey.isPresent()) {
            return fluidKey.get();
        }
        IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime != null) {
            try {
                return itemHelper(runtime).getUniqueId(stack, UidContext.Ingredient);
            } catch (RuntimeException ignored) {
                // Registry fallback keeps startup/reload paths safe.
            }
        }
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private static String displayIngredientKey(ItemStack stack) {
        return FluidRecipeIntegration.fluidKey(stack).orElseGet(() -> ingredientKey(stack));
    }
}
