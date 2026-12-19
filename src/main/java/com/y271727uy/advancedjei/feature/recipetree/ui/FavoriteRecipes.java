package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.mojang.logging.LogUtils;
import com.y271727uy.advancedjei.config.Config;
import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import mezz.jei.gui.overlay.bookmarks.BookmarkOverlay;
import mezz.jei.gui.overlay.elements.IElement;
import net.minecraft.world.item.Items;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class FavoriteRecipes {
    private static List<IElement<?>> panel = List.of();

    public static boolean active() {
        return Config.RECIPE_TREE_ENABLED.get() && !panel.isEmpty();
    }

    public static List<IElement<?>> elements() {
        return panel;
    }

    public static void clearPanel() {
        panel = List.of();
    }

    public static void showPanel(boolean show) {
        var runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime == null || !(runtime.getBookmarkOverlay() instanceof BookmarkOverlay overlay)) return;
        if (show && entries.isEmpty() && panel.isEmpty()) return;
        var next = new java.util.ArrayList<IElement<?>>();
        if (show) {
            entries.forEach((key, tag) -> {
                var output = ItemStack.of(tag.copy());
                var icon = output.isEmpty() ? new ItemStack(Items.BARRIER) : output;
                FluidRecipeIntegration.toTyped(runtime.getIngredientManager(), icon)
                    .ifPresent(typed -> next.add(new FavoriteRecipeElement<>(key, output, typed)));
            });
        }
        panel = List.copyOf(next);
        overlay.getBookmarkList().notifyListenersOfChange();
    }

    private static final Path FILE = Config.directory().resolve("favorite_recipes.nbt");
    private static final Map<String, CompoundTag> entries = new LinkedHashMap<>();
    private static boolean readable = true;

    static {
        try {
            if (Files.exists(FILE)) {
                var saved = NbtIo.readCompressed(FILE.toFile()).getList("recipes", 10);
                for (int i = 0; i < saved.size(); i++) {
                    var entry = saved.getCompound(i);
                    entries.put(entry.getString("key"), entry.getCompound("output"));
                }
            }
        } catch (IOException | RuntimeException ex) {
            readable = false;
            LogUtils.getLogger().error("Cannot load favorite recipes", ex);
        }
    }

    static boolean contains(String key) {
        return entries.containsKey(key);
    }

    static void toggle(String key, ItemStack stack) {
        if (!readable) return;
        var next = new LinkedHashMap<>(entries);
        if (next.remove(key) == null) next.put(key, stack.save(new CompoundTag()));
        var list = new net.minecraft.nbt.ListTag();
        next.forEach((id, output) -> {
            var tag = new CompoundTag();
            tag.putString("key", id);
            tag.put("output", output);
            list.add(tag);
        });
        var root = new CompoundTag();
        root.put("recipes", list);
        try {
            Files.createDirectories(FILE.getParent());
            Path temp = FILE.resolveSibling("favorite_recipes.nbt.tmp");
            NbtIo.writeCompressed(root, temp.toFile());
            Files.move(temp, FILE, StandardCopyOption.REPLACE_EXISTING);
            entries.clear();
            entries.putAll(next);
            if (active()) showPanel(true);
        } catch (IOException ex) {
            LogUtils.getLogger().error("Cannot save favorite recipes", ex);
        }
    }
}
