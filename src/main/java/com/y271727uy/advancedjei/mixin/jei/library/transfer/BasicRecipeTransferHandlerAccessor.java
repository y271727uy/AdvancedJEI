package com.y271727uy.advancedjei.mixin.jei.library.transfer;

import mezz.jei.api.recipe.transfer.IRecipeTransferInfo;
import mezz.jei.library.transfer.BasicRecipeTransferHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = BasicRecipeTransferHandler.class, remap = false)
public interface BasicRecipeTransferHandlerAccessor {
    @Accessor("transferInfo")
    IRecipeTransferInfo<?, ?> jeiPlusPlus$getTransferInfo();
}
