package com.y271727uy.advancedjei.integration.jei;

import com.y271727uy.advancedjei.AdvancedJEI;
import com.y271727uy.advancedjei.config.Config;
import mezz.jei.api.constants.ModIds;
import net.mezzdev.config.gui.api.ConfigGuiPlugin;
import net.mezzdev.config.gui.api.IConfigGuiPlugin;
import net.mezzdev.config.gui.api.IConfigGuiRegistration;
import net.minecraft.network.chat.Component;

@ConfigGuiPlugin
public final class AdvancedJeiConfigGuiPlugin implements IConfigGuiPlugin {
    @Override
    public String getModId() {
        return ModIds.JEI_ID;
    }

    @Override
    public void register(IConfigGuiRegistration registration) {
        registration.configureScreen(screen -> screen.addCategory(AdvancedJEI.MODID)
            .setTitle(Component.translatable("config.advancedjei.integration"))
            .setDescription(Component.translatable("config.advancedjei.integration.description"))
            .addValue(Config.RECIPE_TREE_ENABLED)
            .addValue(Config.DISABLED_RECIPE_TYPES));
    }
}
