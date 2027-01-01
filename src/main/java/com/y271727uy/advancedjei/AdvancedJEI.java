package com.y271727uy.advancedjei;

import com.y271727uy.advancedjei.api.autocraft.RegisterAutoCraftEvent;
import com.y271727uy.advancedjei.config.Config;
import com.y271727uy.advancedjei.feature.recipetree.server.AutoCraftRegistry;
import com.y271727uy.advancedjei.feature.recipetree.server.CraftNetwork;
import com.y271727uy.advancedjei.feature.recipetree.server.CraftTasks;
import com.y271727uy.advancedjei.feature.chess.ChessNetwork;
import net.minecraftforge.fml.ModLoader;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;

@Mod(AdvancedJEI.MODID)
public final class AdvancedJEI {
    public static final String MODID = "advancedjei";

    public AdvancedJEI() {
        AutoCraftRegistry.registerBuiltins();
        ChessNetwork.register();
        CraftNetwork.register();
        CraftTasks.register();
        FMLJavaModLoadingContext.get().getModEventBus().addListener(this::onCommonSetup);
        if (FMLEnvironment.dist.isClient()) {
            Config.register();
        }
    }

    private void onCommonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            try {
                ModLoader.get().postEvent(new RegisterAutoCraftEvent(AutoCraftRegistry.openRegistration()));
            } finally {
                AutoCraftRegistry.freeze();
            }
        });
    }
}

