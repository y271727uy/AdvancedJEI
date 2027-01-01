package com.y271727uy.advancedjei.mixin.crafting;

import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SmithingTrimRecipe.class)
public interface SmithingTrimRecipeAccessor {
    @Accessor("template")
    Ingredient advancedjei$getTemplate();

    @Accessor("base")
    Ingredient advancedjei$getBase();

    @Accessor("addition")
    Ingredient advancedjei$getAddition();
}
