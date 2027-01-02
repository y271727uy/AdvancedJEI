package com.y271727uy.advancedjei.feature.recipetree.integration;


import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.ingredients.IIngredientRenderer;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.common.gui.JeiTooltip;
import mezz.jei.common.platform.Services;
import mezz.jei.common.util.SafeIngredientUtil;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Builds JEI tooltips for the recipe tree's ingredients. */
public final class JeiTooltipIntegration {
    private static final String TAG_CONTENT_COMPONENT =
        "mezz.jei.library.gui.ingredients.TagContentTooltipComponent";

    private static final Method SAFE_TOOLTIP_METHOD = resolveSafeTooltipMethod();
    private static final Method SLOT_RENDERER = resolveSlotRenderer();
    private static final TagContentFactory TAG_CONTENT_FACTORY = resolveTagContentFactory();
    private static CachedAlternatives cachedAlternatives;

    private record TagContentFactory(Constructor<?> constructor, boolean expectsManager) {
    }

    private record CachedAlternatives(
        WeakReference<IJeiRuntime> runtime,
        WeakReference<List<ItemStack>> alternatives,
        Component tagLine,
        TooltipComponent content
    ) {
    }

    private JeiTooltipIntegration() {
    }

    private static Method resolveSafeTooltipMethod() {
        // JEI 15.48 renamed getTooltip to getRichTooltip.
        Method[] methods = SafeIngredientUtil.class.getMethods();
        for (String name : List.of("getRichTooltip", "getTooltip")) {
            for (Method method : methods) {
                if (method.getName().equals(name) && method.getParameterCount() == 4) {
                    return method;
                }
            }
        }
        return null;
    }

    // JEI's public slot view does not expose per-slot renderer overrides.
    private static Method resolveSlotRenderer() {
        try {
            var type = Class.forName("mezz.jei.library.gui.ingredients.RecipeSlot", false,
                JeiTooltipIntegration.class.getClassLoader());
            var method = type.getDeclaredMethod("getIngredientRenderer", IIngredientType.class);
            return method.trySetAccessible() ? method : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    // Some custom renderers only implement the pre-player rich tooltip overload.
    // The newer JEI default overload delegates to the plain list instead.
    @SuppressWarnings({"unchecked", "deprecation", "removal"})
    public static <T> void addSlotRendererTooltip(JeiTooltip tooltip, IRecipeSlotDrawable slot,
                                                   IIngredientManager manager, ITypedIngredient<T> ingredient) {
        if (SLOT_RENDERER == null || !SLOT_RENDERER.getDeclaringClass().isInstance(slot)) return;
        try {
            var renderer = (IIngredientRenderer<T>) SLOT_RENDERER.invoke(slot, ingredient.getType());
            if (renderer == null || renderer == manager.getIngredientRenderer(ingredient.getType())) return;
            renderer.getTooltip(tooltip, ingredient.getIngredient(), TooltipFlag.Default.NORMAL);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Renderer overrides are optional.
        }
    }

    private static TagContentFactory resolveTagContentFactory() {
        try {
            Class<?> componentType = Class.forName(TAG_CONTENT_COMPONENT);
            for (Constructor<?> constructor : componentType.getDeclaredConstructors()) {
                Class<?>[] parameters = constructor.getParameterTypes();
                if (parameters.length != 2 || parameters[1] != List.class) {
                    continue;
                }
                if (IIngredientManager.class.isAssignableFrom(parameters[0])
                    || parameters[0].isAssignableFrom(IIngredientManager.class)) {
                    constructor.trySetAccessible();
                    return new TagContentFactory(constructor, true);
                }
                if (parameters[0] == IIngredientRenderer.class) {
                    constructor.trySetAccessible();
                    return new TagContentFactory(constructor, false);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // The candidate grid is optional.
        }
        return null;
    }

    public static <T> void addIngredientTooltip(JeiTooltip tooltip, IIngredientManager manager, ITypedIngredient<T> ingredient) {
        if (SAFE_TOOLTIP_METHOD == null) return;
        IIngredientRenderer<T> renderer = manager.getIngredientRenderer(ingredient.getType());
        try {
            SAFE_TOOLTIP_METHOD.invoke(null, tooltip, manager, renderer, ingredient);
        } catch (IllegalAccessException | InvocationTargetException ignored) {
        }
    }

    public static void addAlternatives(JeiTooltip tooltip, IJeiRuntime runtime, List<ItemStack> alternatives) {
        if (runtime == null || alternatives.size() < 2) return;

        CachedAlternatives cached = cachedAlternatives;
        if (cached != null && cached.runtime().get() == runtime && cached.alternatives().get() == alternatives) {
            if (cached.tagLine() != null) tooltip.add(cached.tagLine());
            if (cached.content() != null) tooltip.add(cached.content());
            return;
        }

        IIngredientManager manager = runtime.getIngredientManager();
        List<ItemStack> displayStacks = new ArrayList<>(alternatives.size());
        List<ITypedIngredient<?>> ingredients = new ArrayList<>(alternatives.size());
        boolean allItemStacks = true;
        for (ItemStack stack : alternatives) {
            if (stack == null || stack.isEmpty()) continue;
            ItemStack display = stack.getCount() == 1 ? stack : FluidRecipeIntegration.copyWithDisplay(stack);
            if (display != stack) {
                display.setCount(1);
            }
            Optional<ITypedIngredient<?>> typed = FluidRecipeIntegration.toTyped(manager, display);
            if (typed.isPresent()) {
                displayStacks.add(display);
                ITypedIngredient<?> value = typed.get();
                ingredients.add(value);
                if (value.getType() != VanillaTypes.ITEM_STACK) {
                    allItemStacks = false;
                }
            }
        }
        if (ingredients.size() < 2) {
            cachedAlternatives = new CachedAlternatives(
                new WeakReference<>(runtime), new WeakReference<>(alternatives), null, null);
            return;
        }

        Component tagLine = null;
        if (allItemStacks) {
            tagLine = manager.getIngredientHelper(VanillaTypes.ITEM_STACK)
                .getTagKeyEquivalent(displayStacks)
                .map(tag -> {
                    Component tagName = Services.PLATFORM.getRenderHelper().getName(tag);
                    return (Component) Component.translatable("advancedjei.recipe_tree.tooltip.tag", tagName)
                        .withStyle(ChatFormatting.GRAY);
                })
                .orElse(null);
        }
        TooltipComponent content = createTagContent(manager, ingredients).orElse(null);
        cachedAlternatives = new CachedAlternatives(
            new WeakReference<>(runtime), new WeakReference<>(alternatives), tagLine, content);
        if (tagLine != null) tooltip.add(tagLine);
        if (content != null) tooltip.add(content);
    }

    public static Optional<TooltipComponent> createTagContent(
        IIngredientManager manager,
        List<ITypedIngredient<?>> ingredients
    ) {
        TagContentFactory factory = TAG_CONTENT_FACTORY;
        if (factory == null) {
            return Optional.empty();
        }
        try {
            Object rendererOrManager = factory.expectsManager()
                ? manager
                : new TagIngredientRenderer(manager);
            return Optional.of((TooltipComponent) factory.constructor().newInstance(rendererOrManager, ingredients));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // The candidate grid is optional.
        }
        return Optional.empty();
    }

    private record TagIngredientRenderer(IIngredientManager manager) implements IIngredientRenderer<ITypedIngredient<?>> {
        @Override
        public void render(GuiGraphics graphics, ITypedIngredient<?> ingredient) {
            renderIngredient(graphics, ingredient);
        }

        private <T> void renderIngredient(GuiGraphics graphics, ITypedIngredient<T> ingredient) {
            manager.getIngredientRenderer(ingredient.getType()).render(graphics, ingredient.getIngredient(), 0, 0);
        }

        @Override
        public List<Component> getTooltip(ITypedIngredient<?> ingredient, TooltipFlag flag) {
            return List.of();
        }
    }
}
