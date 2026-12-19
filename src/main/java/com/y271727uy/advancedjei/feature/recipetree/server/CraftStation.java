package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.mixin.crafting.ResultSlotAccessor;
import net.minecraft.world.inventory.*;
import java.util.List;

public record CraftStation(CraftingContainer grid, Slot result, List<Slot> inputs) {
    // Discover a single physical grid from its result slot, independent of menu slot order.
    public static CraftStation find(AbstractContainerMenu menu) {
        Slot result = null;
        for (Slot slot : menu.slots) {
            if (!(slot instanceof ResultSlot)) continue;
            if (result != null) return null;
            result = slot;
        }
        if (!(result instanceof ResultSlotAccessor accessor)) return null;
        var grid = accessor.advancedjei$getGrid();
        if (!(grid instanceof TransientCraftingContainer) || grid.getWidth() < 1 || grid.getWidth() > 3
            || grid.getHeight() < 1 || grid.getHeight() > 3
            || grid.getContainerSize() != grid.getWidth() * grid.getHeight()) return null;
        Slot[] inputs = new Slot[grid.getContainerSize()];
        for (Slot slot : menu.slots) {
            if (slot.container != grid) continue;
            int index = slot.getContainerSlot();
            if (index < 0 || index >= inputs.length || inputs[index] != null) return null;
            inputs[index] = slot;
        }
        for (Slot input : inputs) if (input == null) return null;
        return new CraftStation(grid, result, List.of(inputs));
    }
}
