package com.y271727uy.advancedjei.feature.recipetree.core.util;

import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

public final class IngredientKeys {
    private record Helper(IJeiRuntime owner, IIngredientHelper<ItemStack> items) {}
    private static volatile Helper cached;

    private IngredientKeys() {}

    public static void clear() {
        cached = null;
    }

    public static String ingredientKey(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "minecraft:air";
        return FluidRecipeIntegration.fluidKey(stack).orElseGet(() -> itemId(stack));
    }

    private static String itemId(ItemStack item) {
        var jei = DirectoryRecipePlugin.getJeiRuntime();
        if (jei != null) {
            try {
                Helper helper = cached;
                if (helper == null || helper.owner != jei) {
                    helper = new Helper(jei, jei.getIngredientManager().getIngredientHelper(VanillaTypes.ITEM_STACK));
                    cached = helper;
                }
                return helper.items.getUniqueId(item, UidContext.Ingredient);
            } catch (RuntimeException unavailable) {
                // JEI can be between runtime generations during a reload.
            }
        }
        return BuiltInRegistries.ITEM.getKey(item.getItem()).toString();
    }
}
