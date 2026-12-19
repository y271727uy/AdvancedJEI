package com.y271727uy.advancedjei;

import com.y271727uy.advancedjei.config.Config;
import com.y271727uy.advancedjei.feature.recipetree.server.CraftNetwork;
import com.y271727uy.advancedjei.feature.recipetree.server.CraftTasks;
import com.y271727uy.advancedjei.feature.chess.ChessNetwork;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

@Mod(AdvancedJEI.MODID)
public final class AdvancedJEI {
    public static final String MODID = "advancedjei";

    public AdvancedJEI() {
        ChessNetwork.register();
        CraftNetwork.register();
        CraftTasks.register();
        if (FMLEnvironment.dist.isClient()) {
            Config.register();
        }
    }
}

