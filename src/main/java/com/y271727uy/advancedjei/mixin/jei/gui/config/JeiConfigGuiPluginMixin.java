package com.y271727uy.advancedjei.mixin.jei.gui.config;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.y271727uy.advancedjei.config.Config;
import net.mezzdev.config.gui.api.IQuickConfigMenu;
import net.mezzdev.config.gui.api.IQuickConfigMenuBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "mezz.jei.gui.config.JeiConfigGuiPlugin", remap = false)
public abstract class JeiConfigGuiPluginMixin {
    @WrapOperation(
        method = "createQuickMenu",
        at = @At(
            value = "INVOKE",
            target = "Lnet/mezzdev/config/gui/api/IQuickConfigMenuBuilder;build()Lnet/mezzdev/config/gui/api/IQuickConfigMenu;"
        ),
        require = 0
    )
    private static IQuickConfigMenu advancedjei$addQuickMenuOptions(
        IQuickConfigMenuBuilder builder,
        Operation<IQuickConfigMenu> original
    ) {
        return original.call(builder.addAdditional(Config.RECIPE_TREE_ENABLED));
    }
}
