package com.y271727uy.advancedjei.feature.recipetree.input;

import com.y271727uy.advancedjei.input.AdvancedKeys;

import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeScreen;
import com.y271727uy.advancedjei.feature.recipetree.transfer.RecipeTreeTransfer;


import com.y271727uy.advancedjei.AdvancedJEI;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraftforge.fml.common.Mod;

/** Keeps recipe-tree crafting independent of render rate and container rendering overrides. */
@Mod.EventBusSubscriber(modid = AdvancedJEI.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class RecipeTreeClientEvents {
    private RecipeTreeClientEvents() {
    }

    private static boolean shortcutHeld;

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        var key = InputConstants.getKey(event.getKeyCode(), event.getScanCode());
        if (!AdvancedKeys.CHAIN.pressed(key)) return;
        var mc = Minecraft.getInstance();
        var window = mc.getWindow();
        double x = mc.mouseHandler.xpos() * window.getGuiScaledWidth() / window.getScreenWidth();
        double y = mc.mouseHandler.ypos() * window.getGuiScaledHeight() / window.getScreenHeight();
        if (shortcutHeld || RecipeChainShortcut.handle(event.getScreen(), x, y)) {
            shortcutHeld = true;
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onKeyReleased(ScreenEvent.KeyReleased.Pre event) {
        if (AdvancedKeys.CHAIN.matches(event.getKeyCode(), event.getScanCode())) shortcutHeld = false;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (AdvancedKeys.CHAIN.pressed(InputConstants.Type.MOUSE.getOrCreate(event.getButton()))
            && RecipeChainShortcut.handle(event.getScreen(), event.getMouseX(), event.getMouseY())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.START) return;
        // A foreground opening already spends this frame's exploration budget in render().
        if (Minecraft.getInstance().screen instanceof RecipeTreeScreen screen && screen.openingTree()) return;
        RecipeLookup.advancePreviews();
        RecipeTreeSession.advanceFrame();
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        // The transfer validates its lifecycle even while paused or disconnected.
        RecipeTreeTransfer.tick();
        if (minecraft.player != null && minecraft.level != null
            && minecraft.screen != null && !minecraft.isPaused()
            && DirectoryRecipePlugin.getJeiRuntime() != null) {
            RecipeTreeFavorites.refreshThrottled();
        }
    }

    @SubscribeEvent
    public static void onScreenClosing(ScreenEvent.Closing event) {
        shortcutHeld = false;
        // Closing the tree or JEI recipe screen to expose its container must not
        // cancel a queue that has just been started from that child screen.
        if (event.getScreen() instanceof AbstractContainerScreen<?> screen) {
            RecipeTreeTransfer.beforeContainerClose(screen.getMenu());
        }
    }
}
