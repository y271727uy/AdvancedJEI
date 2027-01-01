package com.y271727uy.advancedjei.feature.recipetree.transfer;

import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeScreen;
import mezz.jei.api.runtime.IRecipesGui;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;

final class TransferScreens {
    private static final int MAX_LAYERS = 6;

    private TransferScreens() {}

    static AbstractContainerScreen<?> containerScreen() {
        Screen top = Minecraft.getInstance().screen;
        return locate(top instanceof RecipeTreeScreen tree ? tree.parentScreen() : top, MAX_LAYERS);
    }

    private static AbstractContainerScreen<?> locate(Screen layer, int remaining) {
        if (remaining == 0) return null;
        if (layer instanceof AbstractContainerScreen<?> container) return container;
        if (layer instanceof RecipeTreeScreen tree) return locate(tree.parentScreen(), remaining - 1);
        if (layer instanceof IRecipesGui gui) {
            var next = gui.getParentScreen().orElse(null);
            if (next != layer) return locate(next, remaining - 1);
        }
        return null;
    }

    static boolean exposeParentContainer() {
        var client = Minecraft.getInstance();
        if (containerScreen() == null) return false;
        if (!(client.screen instanceof RecipeTreeScreen tree)) return true;

        tree.onClose();
        int remaining = MAX_LAYERS;
        while (remaining-- > 0 && client.screen instanceof IRecipesGui
            && !(client.screen instanceof AbstractContainerScreen<?>)) {
            client.screen.onClose();
        }
        return containerScreen() != null;
    }
}
