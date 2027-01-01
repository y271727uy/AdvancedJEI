package com.y271727uy.advancedjei.mixin.jei.gui.overlay.ingredients;

import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;

import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.ingredients.rendering.BatchRenderElement;
import mezz.jei.common.collect.ListMultiMap;
import mezz.jei.gui.overlay.elements.IElement;
import mezz.jei.gui.overlay.ingredients.IngredientListRenderer;
import mezz.jei.gui.overlay.ingredients.IngredientListSlot;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import java.util.Iterator;
import java.util.List;

/** Preserve recipe-tree structural row padding in JEI 15.75 bookmark grids. */
@Mixin(value = IngredientListRenderer.class, remap = false)
public abstract class IngredientListRendererMixin {
    @Shadow @Final private List<IngredientListSlot> slots;
    @Shadow @Final private ListMultiMap<IIngredientType<?>, BatchRenderElement<?>> renderElementsByType;
    @Shadow @Final private List<IDrawable> renderOverlays;
    @Shadow private int blocked;

    @Shadow
    private void addRenderElement(IngredientListSlot slot) {
        throw new AssertionError("Mixin shadow must be replaced by JEI's render batch method");
    }

    /** Lists without recipe-tree row breaks keep JEI's own layout, including other mods' hooks into it. */
    @WrapMethod(method = "set(ILjava/util/List;)V", remap = false)
    private void advancedjei$setWithRowBreaks(int startIndex, List<IElement<?>> ingredientList, Operation<Void> original) {
        if (!RecipeTreeFavorites.containsRowBreaks(ingredientList)) {
            original.call(startIndex, ingredientList);
            return;
        }
        renderElementsByType.clear();
        renderOverlays.clear();
        blocked = 0;
        var entries = ingredientList.listIterator(startIndex);
        for (var cell : slots) {
            if (cell.isBlocked()) {
                blocked++;
            } else {
                var next = advancedjei$nextCell(entries);
                if (next != null) {
                    cell.setElement(next);
                    addRenderElement(cell);
                    continue;
                }
            }
            cell.clear();
        }
    }

    @org.spongepowered.asm.mixin.Unique
    private static IElement<?> advancedjei$nextCell(Iterator<IElement<?>> entries) {
        while (entries.hasNext()) {
            var entry = entries.next();
            if (RecipeTreeFavorites.isRowBreak(entry)) break;
            if (entry.isVisible()) return entry;
        }
        return null;
    }
}
