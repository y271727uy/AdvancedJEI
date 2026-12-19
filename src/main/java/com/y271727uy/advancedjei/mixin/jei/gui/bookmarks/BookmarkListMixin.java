package com.y271727uy.advancedjei.mixin.jei.gui.bookmarks;

import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;

import com.y271727uy.advancedjei.feature.recipetree.ui.FavoriteRecipes;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.y271727uy.advancedjei.feature.bookmark.NativeBookmarks;
import mezz.jei.gui.bookmarks.BookmarkList;
import mezz.jei.gui.bookmarks.IBookmark;
import mezz.jei.gui.overlay.elements.IElement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

@Mixin(value = BookmarkList.class, remap = false)
public abstract class BookmarkListMixin {
    @Unique
    private List<IElement<?>> advancedjei$lastProjected;
    @Unique
    private List<IElement<?>> advancedjei$lastSynthetic;
    @Unique
    private List<IElement<?>> advancedjei$lastCombined;

    @Inject(method = "notifyListenersOfChange()V", at = @At("HEAD"), remap = false)
    private void jeiPlusPlus$alignTreeRowsBeforeBookmarkLayout(CallbackInfo ci) {
        RecipeTreeFavorites.bind((BookmarkList) (Object) this);
        RecipeTreeFavorites.refreshBeforeBookmarkListNotification();
    }

    @ModifyReturnValue(method = "getElements()Ljava/util/List;", at = @At("RETURN"), remap = false)
    private List<IElement<?>> jeiPlusPlus$appendRecipeTreeEntries(List<IElement<?>> elements) {
        RecipeTreeFavorites.bind((BookmarkList) (Object) this);
        List<IElement<?>> projected = NativeBookmarks.project((BookmarkList) (Object) this, elements);
        if (FavoriteRecipes.active()) return FavoriteRecipes.elements();
        List<IElement<?>> synthetic = RecipeTreeFavorites.elements();
        if (synthetic.isEmpty()) return projected;
        if (projected == advancedjei$lastProjected
            && synthetic == advancedjei$lastSynthetic
            && advancedjei$lastCombined != null) {
            return advancedjei$lastCombined;
        }
        List<IElement<?>> combined = new ArrayList<>(projected.size() + synthetic.size());
        combined.addAll(projected);
        combined.addAll(synthetic);
        boolean hasRowBreaks = RecipeTreeFavorites.containsRowBreaks(projected)
            || RecipeTreeFavorites.containsRowBreaks(synthetic);
        List<IElement<?>> result = RecipeTreeFavorites.wrapWithRowBreaks(combined, hasRowBreaks);
        advancedjei$lastProjected = projected;
        advancedjei$lastSynthetic = synthetic;
        advancedjei$lastCombined = result;
        return result;
    }

    @Inject(method = "remove(Lmezz/jei/gui/bookmarks/IBookmark;)Z", at = @At("HEAD"), remap = false)
    private void advancedjei$rememberRemoved(IBookmark bookmark, CallbackInfoReturnable<Boolean> cir,
            @com.llamalad7.mixinextras.sugar.Share("removedKey") com.llamalad7.mixinextras.sugar.ref.LocalRef<String> key) {
        key.set(NativeBookmarks.removalKey(bookmark));
    }

    @Inject(method = "remove(Lmezz/jei/gui/bookmarks/IBookmark;)Z", at = @At("RETURN"), remap = false)
    private void advancedjei$forgetRemoved(IBookmark bookmark, CallbackInfoReturnable<Boolean> cir,
            @com.llamalad7.mixinextras.sugar.Share("removedKey") com.llamalad7.mixinextras.sugar.ref.LocalRef<String> key) {
        if (cir.getReturnValue()) NativeBookmarks.removed(key.get());
    }

    @WrapMethod(method = "moveBookmark(Lmezz/jei/gui/bookmarks/IBookmark;I)V", remap = false)
    private void advancedjei$moveVisible(IBookmark bookmark, int index, Operation<Void> original) {
        // Only JEI's live drag uses a projected slot index. API callers use native indices.
        if (!bookmark.isVisible() && NativeBookmarks.drop(bookmark, index)) return;
        original.call(bookmark, index);
    }

    @ModifyReturnValue(method = "isEmpty()Z", at = @At("RETURN"), remap = false)
    private boolean jeiPlusPlus$keepSyntheticEntriesVisible(boolean empty) {
        if (FavoriteRecipes.active()) return FavoriteRecipes.elements().isEmpty();
        return empty && RecipeTreeFavorites.elements().isEmpty();
    }
}
