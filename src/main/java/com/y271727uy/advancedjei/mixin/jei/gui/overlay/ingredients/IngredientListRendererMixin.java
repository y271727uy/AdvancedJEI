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
    private void jeiPlusPlus$setWithRowBreaks(int startIndex, List<IElement<?>> ingredientList, Operation<Void> original) {
        if (!RecipeTreeFavorites.containsRowBreaks(ingredientList)) {
            original.call(startIndex, ingredientList);
            return;
        }
        renderElementsByType.clear();
        renderOverlays.clear();
        blocked = 0;
        Iterator<IElement<?>> iterator = ingredientList.listIterator(startIndex);
        for (IngredientListSlot slot : slots) {
            if (slot.isBlocked()) {
                slot.clear();
                blocked++;
                continue;
            }
            boolean assigned = false;
            while (iterator.hasNext()) {
                IElement<?> element = iterator.next();
                if (RecipeTreeFavorites.isRowBreak(element)) {
                    // Structural padding consumes a cell without a render or click target.
                    slot.clear();
                    assigned = true;
                    break;
                }
                if (!element.isVisible()) {
                    continue;
                }
                slot.setElement(element);
                addRenderElement(slot);
                assigned = true;
                break;
            }
            if (!assigned) {
                slot.clear();
            }
        }
    }
}
