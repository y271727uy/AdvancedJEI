package com.y271727uy.advancedjei.mixin.jei.gui.input;

import com.y271727uy.advancedjei.integration.jei.JeiExtraInputArea;
import mezz.jei.gui.input.GuiInputScene;
import mezz.jei.gui.input.InputArea;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;
import java.util.Optional;

@Mixin(value = GuiInputScene.class, remap = false)
public abstract class JeiInputSceneMixin {
    @Shadow @Final private List<InputArea> inputAreas;

    @ModifyReturnValue(method = "findTarget(DD)Ljava/util/Optional;", at = @At("RETURN"), remap = false)
    private Optional<InputArea> jeiPlusPlus$extraAreas(Optional<InputArea> target, double x, double y) {
        InputArea nativeTarget = target.orElse(null);
        for (InputArea area : inputAreas) {
            if (area == nativeTarget) return target;
            if (area.area() instanceof JeiExtraInputArea extra && extra.jeiPlusPlus$containsExtraInput(x, y)) {
                return Optional.of(area);
            }
        }
        return target;
    }
}
