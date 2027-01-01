package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.api.autocraft.AutoCraftApi;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftClientStorageProvider;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftRegistrar;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStorageProvider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import org.jetbrains.annotations.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

public final class AutoCraftRegistry {
    private record Entry(AutoCraftStation<?> station, int priority, int order) {}

    private static final Object LOCK = new Object();
    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static final List<Entry> MUTABLE_STATIONS = new ArrayList<>();
    private static final List<AutoCraftStorageProvider> MUTABLE_STORAGES = new ArrayList<>();
    private static final List<AutoCraftClientStorageProvider> MUTABLE_CLIENT_STORAGES = new ArrayList<>();
    private static final List<Function<Object, @Nullable Recipe<?>>> MUTABLE_UNWRAPPERS = new ArrayList<>();

    private static volatile List<Entry> STATIONS = List.of();
    private static volatile List<AutoCraftStorageProvider> STORAGES = List.of();
    private static volatile List<AutoCraftClientStorageProvider> CLIENT_STORAGES = List.of();
    private static volatile List<Function<Object, @Nullable Recipe<?>>> UNWRAPPERS = List.of();
    private static volatile boolean builtinsRegistered;
    private static volatile boolean frozen;

    private static final AutoCraftRegistrar REGISTRAR = new AutoCraftRegistrar() {
        @Override
        public void registerStation(AutoCraftStation<?> station, int priority) {
            Objects.requireNonNull(station, "station");
            synchronized (LOCK) {
                ensureMutable();
                addStationLocked(station, priority);
            }
            ServerRecipeIndex.reset();
        }

        @Override
        public void registerStorage(AutoCraftStorageProvider provider) {
            Objects.requireNonNull(provider, "provider");
            synchronized (LOCK) {
                ensureMutable();
                MUTABLE_STORAGES.add(provider);
                STORAGES = List.copyOf(MUTABLE_STORAGES);
            }
        }

        @Override
        public void registerClientStorage(AutoCraftClientStorageProvider provider) {
            Objects.requireNonNull(provider, "provider");
            synchronized (LOCK) {
                ensureMutable();
                MUTABLE_CLIENT_STORAGES.add(provider);
                CLIENT_STORAGES = List.copyOf(MUTABLE_CLIENT_STORAGES);
            }
        }

        @Override
        public void registerRecipeUnwrapper(Function<Object, @Nullable Recipe<?>> unwrapper) {
            Objects.requireNonNull(unwrapper, "unwrapper");
            synchronized (LOCK) {
                ensureMutable();
                MUTABLE_UNWRAPPERS.add(unwrapper);
                UNWRAPPERS = List.copyOf(MUTABLE_UNWRAPPERS);
            }
        }
    };

    private AutoCraftRegistry() {}

    public static void registerBuiltins() {
        synchronized (LOCK) {
            if (builtinsRegistered) return;
            ensureMutable();
            builtinsRegistered = true;
            addStationLocked(StonecutterMachine.STATION, AutoCraftApi.BUILTIN_PRIORITY);
            addStationLocked(SmithingMachine.STATION, AutoCraftApi.BUILTIN_PRIORITY);
            addStationLocked(CookingMachine.STATION, AutoCraftApi.BUILTIN_PRIORITY);
        }
    }

    public static AutoCraftRegistrar openRegistration() {
        return REGISTRAR;
    }

    public static void freeze() {
        synchronized (LOCK) {
            frozen = true;
            STATIONS = List.copyOf(MUTABLE_STATIONS);
            STORAGES = List.copyOf(MUTABLE_STORAGES);
            CLIENT_STORAGES = List.copyOf(MUTABLE_CLIENT_STORAGES);
            UNWRAPPERS = List.copyOf(MUTABLE_UNWRAPPERS);
        }
        ServerRecipeIndex.reset();
    }

    public static boolean isFrozen() {
        return frozen;
    }

    private static void ensureMutable() {
        if (frozen) {
            throw new IllegalStateException("AdvancedJEI AutoCraftRegistry is frozen after mod setup");
        }
    }

    private static void addStationLocked(AutoCraftStation<?> station, int priority) {
        MUTABLE_STATIONS.add(new Entry(station, priority, SEQUENCE.getAndIncrement()));
        MUTABLE_STATIONS.sort(Comparator.comparingInt(Entry::priority).reversed().thenComparingInt(Entry::order));
        STATIONS = List.copyOf(MUTABLE_STATIONS);
    }

    public static boolean supportsMenu(@Nullable AbstractContainerMenu menu) {
        if (menu == null) return false;
        return findOverride(menu) != null || CraftStation.find(menu) != null || findFallback(menu) != null;
    }

    public static boolean isOccupied(@Nullable AbstractContainerMenu menu) {
        if (menu == null) return false;
        var override = findOverride(menu);
        if (override != null) return checkOccupied(override, menu);
        var grid = CraftStation.find(menu);
        if (grid != null) return !grid.grid().isEmpty();
        var fallback = findFallback(menu);
        return fallback != null && checkOccupied(fallback, menu);
    }

    static @Nullable AutoCraftStation<?> findOverride(AbstractContainerMenu menu) {
        for (var entry : STATIONS) {
            if (entry.priority() < 0) break;
            if (matchesMenu(entry.station(), menu)) return entry.station();
        }
        return null;
    }

    static @Nullable AutoCraftStation<?> findFallback(AbstractContainerMenu menu) {
        for (var entry : STATIONS) {
            if (entry.priority() >= 0) continue;
            if (matchesMenu(entry.station(), menu)) return entry.station();
        }
        return null;
    }

    static Collection<RecipeType<?>> indexedRecipeTypes() {
        var types = new LinkedHashSet<RecipeType<?>>();
        types.add(RecipeType.CRAFTING);
        for (var entry : STATIONS) {
            var stationTypes = entry.station().recipeTypes();
            if (stationTypes != null) types.addAll(stationTypes);
        }
        return types;
    }

    static boolean isIndexable(Recipe<?> recipe) {
        if (recipe instanceof ShapedRecipe || recipe instanceof ShapelessRecipe) {
            return !recipe.isSpecial();
        }
        var type = recipe.getType();
        for (var entry : STATIONS) {
            var stationTypes = entry.station().recipeTypes();
            if (stationTypes != null && stationTypes.contains(type) && entry.station().isIndexable(recipe)) {
                return true;
            }
        }
        return false;
    }

    static List<Ingredient> ingredients(Recipe<?> recipe) {
        if (recipe instanceof ShapedRecipe || recipe instanceof ShapelessRecipe) {
            return recipe.getIngredients();
        }
        var type = recipe.getType();
        for (var entry : STATIONS) {
            var stationTypes = entry.station().recipeTypes();
            if (stationTypes != null && stationTypes.contains(type)) {
                var custom = entry.station().ingredients(recipe);
                if (custom != null && !custom.isEmpty()) return custom;
            }
        }
        return recipe.getIngredients();
    }

    public static @Nullable Recipe<?> unwrapRecipe(@Nullable Object raw) {
        if (raw == null) return null;
        if (raw instanceof Recipe<?> recipe) return recipe;
        for (var unwrapper : UNWRAPPERS) {
            Recipe<?> recipe = unwrapper.apply(raw);
            if (recipe != null) return recipe;
        }
        return null;
    }

    static List<AutoCraftStorageProvider> storages() {
        return STORAGES;
    }

    public static List<AutoCraftClientStorageProvider> clientStorages() {
        return CLIENT_STORAGES;
    }

    @SuppressWarnings("unchecked")
    private static <M extends AbstractContainerMenu> boolean matchesMenu(AutoCraftStation<M> station, AbstractContainerMenu menu) {
        return station.menuClass().isInstance(menu) && station.supportsMenu((M) menu);
    }

    @SuppressWarnings("unchecked")
    private static <M extends AbstractContainerMenu> boolean checkOccupied(AutoCraftStation<M> station, AbstractContainerMenu menu) {
        return station.isOccupied((M) menu);
    }

    static void clearForTest() {
        synchronized (LOCK) {
            frozen = false;
            builtinsRegistered = false;
            MUTABLE_STATIONS.clear();
            MUTABLE_STORAGES.clear();
            MUTABLE_CLIENT_STORAGES.clear();
            MUTABLE_UNWRAPPERS.clear();
            STATIONS = List.of();
            STORAGES = List.of();
            CLIENT_STORAGES = List.of();
            UNWRAPPERS = List.of();
        }
        ServerRecipeIndex.reset();
    }
}
