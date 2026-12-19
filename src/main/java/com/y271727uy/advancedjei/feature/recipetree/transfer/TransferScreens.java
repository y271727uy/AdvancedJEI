package com.y271727uy.advancedjei.feature.recipetree.transfer;

import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeScreen;
import mezz.jei.api.runtime.IRecipesGui;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;

final class TransferScreens {
    private TransferScreens() {
    }

    static AbstractContainerScreen<?> containerScreen() {
        Minecraft minecraft = Minecraft.getInstance();
        Screen current = minecraft.screen;
        if (current instanceof RecipeTreeScreen treeScreen) {
            current = treeScreen.parentScreen();
        }
        return findContainerScreen(current);
    }

    static boolean exposeParentContainer() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen instanceof RecipeTreeScreen treeScreen) {
            if (findContainerScreen(treeScreen.parentScreen()) == null) {
                return false;
            }
            treeScreen.onClose();
            closeRecipeGuiLayers();
        }
        return containerScreen() != null;
    }

    /** Return through any JEI recipe GUI layers to the actual container screen. */
    private static void closeRecipeGuiLayers() {
        Minecraft minecraft = Minecraft.getInstance();
        for (int depth = 0; depth < 6; depth++) {
            Screen screen = minecraft.screen;
            if (screen == null
                || screen instanceof AbstractContainerScreen<?>
                || !(screen instanceof IRecipesGui)) {
                return;
            }
            screen.onClose();
        }
    }

    /** Follow JEI parent screens to the actual container through the public API. */
    private static AbstractContainerScreen<?> findContainerScreen(Screen start) {
        Screen current = start;
        for (int depth = 0; current != null && depth < 6; depth++) {
            if (current instanceof AbstractContainerScreen<?> screen) {
                return screen;
            }
            Screen parent = parentScreenOf(current);
            if (parent == current) {
                break;
            }
            current = parent;
        }
        return null;
    }

    private static Screen parentScreenOf(Screen screen) {
        if (screen instanceof RecipeTreeScreen treeScreen) {
            return treeScreen.parentScreen();
        }
        if (screen instanceof IRecipesGui recipesGui) {
            return recipesGui.getParentScreen().orElse(null);
        }
        return null;
    }
}
