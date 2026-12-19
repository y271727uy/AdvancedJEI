package com.y271727uy.advancedjei.mixin.jei.gui.overlay.ingredients;

import com.y271727uy.advancedjei.feature.chess.ChessOverlay;
import mezz.jei.gui.overlay.IngredientListOverlay;
import mezz.jei.gui.overlay.ingredients.IIngredientListOverlayContents;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = IngredientListOverlay.class, remap = false)
public abstract class ChessSidebarMixin {
    @Shadow @Final private IIngredientListOverlayContents contents;

    @Inject(method = "drawForeground", at = @At("HEAD"))
    private void advancedjei$bindSidebar(CallbackInfo ci) {
        ChessOverlay.bind(contents);
    }
}
