package com.y271727uy.advancedjei.mixin.jei.gui.overlay.ingredients;

import com.y271727uy.advancedjei.feature.chess.ChessOverlay;
import mezz.jei.common.util.ImmutableRect2i;
import mezz.jei.gui.overlay.ingredients.IngredientGridWithNavigation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

@Mixin(value = IngredientGridWithNavigation.class, remap = false)
public abstract class ChessGridMixin {
    @Shadow private Set<ImmutableRect2i> guiExclusionAreas;

    @Inject(method = "drawForeground", at = @At("HEAD"), cancellable = true)
    private void advancedjei$drawPage(Minecraft mc, GuiGraphics graphics, int x, int y, float partialTick, CallbackInfo ci) {
        if (ChessOverlay.draw((IngredientGridWithNavigation) (Object) this, graphics, x, y, guiExclusionAreas)) {
            ci.cancel();
        }
    }

    @Inject(method = "drawTooltips", at = @At("HEAD"), cancellable = true)
    private void advancedjei$tooltip(Minecraft mc, GuiGraphics graphics, int x, int y, CallbackInfo ci) {
        if (ChessOverlay.tooltip(this, graphics, x, y)) ci.cancel();
    }

    @Inject(method = "drawOnForeground", at = @At("HEAD"), cancellable = true)
    private void advancedjei$hideGhost(CallbackInfo ci) {
        if (ChessOverlay.active(this)) ci.cancel();
    }

    @Inject(method = {"getIngredientUnderMouse", "getDraggableIngredientUnderMouse",
            "getKeyboardFocusedIngredients", "getVisibleIngredients"}, at = @At("HEAD"), cancellable = true)
    private void advancedjei$hideIngredients(CallbackInfoReturnable<Stream<?>> cir) {
        if (ChessOverlay.active(this)) cir.setReturnValue(Stream.empty());
    }

    @Inject(method = "beginDrag", at = @At("HEAD"), cancellable = true)
    private void advancedjei$preventDrag(CallbackInfoReturnable<Optional<?>> cir) {
        if (ChessOverlay.active(this)) cir.setReturnValue(Optional.empty());
    }
}
