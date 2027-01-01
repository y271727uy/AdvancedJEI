package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.api.autocraft.AutoCraftApi;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftExecutor;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftSimulation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStation;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStepResult;
import com.y271727uy.advancedjei.api.autocraft.AutoCraftStopReason;
import com.y271727uy.advancedjei.api.autocraft.RegisterAutoCraftEvent;
import com.y271727uy.advancedjei.mixin.crafting.SmithingTransformRecipeAccessor;
import com.y271727uy.advancedjei.mixin.crafting.SmithingTrimRecipeAccessor;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.level.Level;
import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

public final class StationSupportCheck {
    private static void expect(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static Ingredient markerIngredient() {
        return new Ingredient(Stream.empty()) {
            @Override public boolean isEmpty() { return false; }
        };
    }

    private static SmithingRecipe customSmithing(Ingredient template, Ingredient base, Ingredient addition) {
        NonNullList<Ingredient> list = NonNullList.create();
        list.add(template);
        list.add(base);
        list.add(addition);
        return new SmithingRecipe() {
            @Override public boolean isTemplateIngredient(ItemStack stack) { return false; }
            @Override public boolean isBaseIngredient(ItemStack stack) { return false; }
            @Override public boolean isAdditionIngredient(ItemStack stack) { return false; }
            @Override public boolean matches(Container container, Level level) { return false; }
            @Override public ItemStack assemble(Container container, RegistryAccess registryAccess) { return null; }
            @Override public ItemStack getResultItem(RegistryAccess registryAccess) { return null; }
            @Override public ResourceLocation getId() { return ResourceLocation.tryBuild("advancedjei", "test_smithing"); }
            @Override public RecipeSerializer<?> getSerializer() { return null; }
            @Override public NonNullList<Ingredient> getIngredients() { return list; }
        };
    }

    private static final class AccessorTransformRecipe implements SmithingRecipe, SmithingTransformRecipeAccessor {
        private final Ingredient template;
        private final Ingredient base;
        private final Ingredient addition;

        private AccessorTransformRecipe(Ingredient template, Ingredient base, Ingredient addition) {
            this.template = template;
            this.base = base;
            this.addition = addition;
        }

        @Override public Ingredient advancedjei$getTemplate() { return template; }
        @Override public Ingredient advancedjei$getBase() { return base; }
        @Override public Ingredient advancedjei$getAddition() { return addition; }
        @Override public boolean isTemplateIngredient(ItemStack stack) { return false; }
        @Override public boolean isBaseIngredient(ItemStack stack) { return false; }
        @Override public boolean isAdditionIngredient(ItemStack stack) { return false; }
        @Override public boolean matches(Container container, Level level) { return false; }
        @Override public ItemStack assemble(Container container, RegistryAccess registryAccess) { return null; }
        @Override public ItemStack getResultItem(RegistryAccess registryAccess) { return null; }
        @Override public ResourceLocation getId() { return ResourceLocation.tryBuild("advancedjei", "test_transform"); }
        @Override public RecipeSerializer<?> getSerializer() { return null; }
    }

    private static final class AccessorTrimRecipe implements SmithingRecipe, SmithingTrimRecipeAccessor {
        private final Ingredient template;
        private final Ingredient base;
        private final Ingredient addition;

        private AccessorTrimRecipe(Ingredient template, Ingredient base, Ingredient addition) {
            this.template = template;
            this.base = base;
            this.addition = addition;
        }

        @Override public Ingredient advancedjei$getTemplate() { return template; }
        @Override public Ingredient advancedjei$getBase() { return base; }
        @Override public Ingredient advancedjei$getAddition() { return addition; }
        @Override public boolean isTemplateIngredient(ItemStack stack) { return false; }
        @Override public boolean isBaseIngredient(ItemStack stack) { return false; }
        @Override public boolean isAdditionIngredient(ItemStack stack) { return false; }
        @Override public boolean matches(Container container, Level level) { return false; }
        @Override public ItemStack assemble(Container container, RegistryAccess registryAccess) { return null; }
        @Override public ItemStack getResultItem(RegistryAccess registryAccess) { return null; }
        @Override public ResourceLocation getId() { return ResourceLocation.tryBuild("advancedjei", "test_trim"); }
        @Override public RecipeSerializer<?> getSerializer() { return null; }
    }

    private static Recipe<Container> customTypedRecipe(RecipeType<?> type, NonNullList<Ingredient> list) {
        return new Recipe<>() {
            @Override public boolean matches(Container container, Level level) { return false; }
            @Override public ItemStack assemble(Container container, RegistryAccess registryAccess) { return null; }
            @Override public boolean canCraftInDimensions(int width, int height) { return true; }
            @Override public ItemStack getResultItem(RegistryAccess registryAccess) { return null; }
            @Override public ResourceLocation getId() { return ResourceLocation.tryBuild("advancedjei", "test_custom"); }
            @Override public RecipeSerializer<?> getSerializer() { return null; }
            @Override public RecipeType<?> getType() { return type; }
            @Override public NonNullList<Ingredient> getIngredients() { return list; }
        };
    }

    private static AutoCraftStation<AbstractContainerMenu> stubStation(
        RecipeType<?> type,
        List<Ingredient> customIngredients,
        boolean indexable
    ) {
        return new AutoCraftStation<>() {
            @Override public Class<AbstractContainerMenu> menuClass() { return AbstractContainerMenu.class; }
            @Override public Collection<RecipeType<?>> recipeTypes() { return List.of(type); }
            @Override public boolean supportsRecipe(AbstractContainerMenu menu, Recipe<?> recipe) { return recipe.getType() == type; }
            @Override public boolean isIndexable(Recipe<?> recipe) { return indexable; }
            @Override public List<Ingredient> ingredients(Recipe<?> recipe) { return customIngredients; }
            @Override public AutoCraftSimulation simulate(ServerPlayer player, AbstractContainerMenu menu, Recipe<?> recipe, List<ItemStack> inputs) { return null; }
            @Override public AutoCraftExecutor<AbstractContainerMenu> createExecutor(AbstractContainerMenu menu) {
                return (ctx, m, op, count) -> AutoCraftStepResult.pending();
            }
        };
    }

    private record JeiRecipeWrapper(Recipe<?> inner) {}

    public static void main(String[] args) {
        AutoCraftRegistry.clearForTest();
        try {
            // 1. Null-menu safety checks.
            expect(!StonecutterMachine.supports(null), "null menu should not be stonecutter");
            expect(!SmithingMachine.supports(null), "null menu should not be smithing");
            expect(!StonecutterMachine.occupied(null), "null menu should not report stonecutter occupied");
            expect(!SmithingMachine.occupied(null), "null menu should not report smithing occupied");
            expect(!AutoCraftRegistry.supportsMenu(null), "null menu should not be supported by registry");
            expect(!AutoCraftRegistry.isOccupied(null), "null menu should not be occupied in registry");

            // 2. SmithingMachine ingredient extraction (3-slot, transform accessor, trim accessor, unbacked).
            Ingredient template = markerIngredient();
            Ingredient base = markerIngredient();
            Ingredient addition = markerIngredient();

            SmithingRecipe threeSlot = customSmithing(template, base, addition);
            List<Ingredient> threeIngredients = SmithingMachine.ingredients(threeSlot);
            expect(threeIngredients.size() == 3
                && threeIngredients.get(0) == template
                && threeIngredients.get(1) == base
                && threeIngredients.get(2) == addition,
                "custom 3-slot smithing recipe should expose [template, base, addition]");

            var transform = new AccessorTransformRecipe(template, base, addition);
            var transformIngredients = SmithingMachine.ingredients(transform);
            expect(transformIngredients.size() == 3
                && transformIngredients.get(0) == template
                && transformIngredients.get(1) == base
                && transformIngredients.get(2) == addition,
                "SmithingTransformRecipeAccessor should supply [template, base, addition] in slot order");

            var trim = new AccessorTrimRecipe(template, base, addition);
            var trimIngredients = SmithingMachine.ingredients(trim);
            expect(trimIngredients.size() == 3
                && trimIngredients.get(0) == template
                && trimIngredients.get(1) == base
                && trimIngredients.get(2) == addition,
                "SmithingTrimRecipeAccessor should supply [template, base, addition] in slot order");

            var emptyFallback = new SmithingRecipe() {
                @Override public boolean isTemplateIngredient(ItemStack stack) { return false; }
                @Override public boolean isBaseIngredient(ItemStack stack) { return false; }
                @Override public boolean isAdditionIngredient(ItemStack stack) { return false; }
                @Override public boolean matches(Container container, Level level) { return false; }
                @Override public ItemStack assemble(Container container, RegistryAccess registryAccess) { return null; }
                @Override public ItemStack getResultItem(RegistryAccess registryAccess) { return null; }
                @Override public ResourceLocation getId() { return ResourceLocation.tryBuild("advancedjei", "test_unbacked"); }
                @Override public RecipeSerializer<?> getSerializer() { return null; }
            };
            expect(SmithingMachine.ingredients(emptyFallback).isEmpty(),
                "smithing recipe without accessor or 3 getIngredients() should be rejected cleanly");

            // 3. Public API station registration via RegisterAutoCraftEvent, priority ordering, custom ingredients, and indexability.
            var event = new RegisterAutoCraftEvent(AutoCraftRegistry.openRegistration());
            RecipeType<Recipe<Container>> customType = new RecipeType<>() {};
            Ingredient lowIng = markerIngredient();
            Ingredient highIng = markerIngredient();
            var lowStation = stubStation(customType, List.of(lowIng), false);
            var highStation = stubStation(customType, List.of(highIng), true);
            event.registerStation(lowStation, -10);
            event.registerStation(highStation, 10);

            Recipe<Container> customRecipe = customTypedRecipe(customType, NonNullList.create());
            List<Ingredient> resolved = AutoCraftRegistry.ingredients(customRecipe);
            expect(resolved.size() == 1 && resolved.get(0) == highIng,
                "higher priority station should win ingredient resolution");
            expect(AutoCraftRegistry.isIndexable(customRecipe),
                "recipe indexable by any matching registered station should be indexable");

            RecipeType<Recipe<Container>> unindexedType = new RecipeType<>() {};
            event.registerStation(stubStation(unindexedType, List.of(lowIng), false));
            Recipe<Container> unindexedRecipe = customTypedRecipe(unindexedType, NonNullList.create());
            expect(!AutoCraftRegistry.isIndexable(unindexedRecipe),
                "station returning isIndexable=false should exclude recipe from index");

            // 4. JEI recipe unwrapper registration.
            expect(AutoCraftRegistry.unwrapRecipe(customRecipe) == customRecipe,
                "raw Recipe should unwrap directly");
            expect(AutoCraftRegistry.unwrapRecipe(new JeiRecipeWrapper(customRecipe)) == null,
                "unknown wrapper should return null before registration");
            event.registerRecipeUnwrapper(obj -> obj instanceof JeiRecipeWrapper w ? w.inner() : null);
            expect(AutoCraftRegistry.unwrapRecipe(new JeiRecipeWrapper(customRecipe)) == customRecipe,
                "registered unwrapper should extract underlying Recipe");

            // 5. Storage & client storage registration + post-freeze immutability.
            event.registerClientStorage((player, menu, consumer) -> {});
            AutoCraftRegistry.freeze();
            expect(AutoCraftRegistry.isFrozen(), "registry should be frozen after freeze()");
            expect(AutoCraftRegistry.clientStorages().size() == 1, "client storage provider should register");
            boolean listImmutable = false;
            try {
                AutoCraftRegistry.clientStorages().clear();
            } catch (UnsupportedOperationException expected) {
                listImmutable = true;
            }
            expect(listImmutable, "exposed storage list must be immutable");

            boolean rejectedLateStation = false;
            try {
                event.registerStation(lowStation);
            } catch (IllegalStateException expected) {
                rejectedLateStation = true;
            }
            expect(rejectedLateStation, "frozen registry must reject late registrations");

            // 6. AutoCraftStepResult & CraftStop <-> AutoCraftStopReason mapping.
            expect(AutoCraftStepResult.pending().isPending() && !AutoCraftStepResult.pending().isStop(),
                "pending result invariants");
            expect(AutoCraftStepResult.produced(4).producedCount() == 4,
                "produced result count");
            for (AutoCraftStopReason reason : AutoCraftStopReason.values()) {
                CraftStop stop = CraftStop.fromApi(reason);
                expect(stop.toApi() == reason, "round-trip stop reason failed for " + reason);
            }
            expect(AutoCraftApi.maxInputs() >= 81,
                "API maxInputs() should support up to 9x9 grids");
        } finally {
            AutoCraftRegistry.clearForTest();
        }
    }
}
