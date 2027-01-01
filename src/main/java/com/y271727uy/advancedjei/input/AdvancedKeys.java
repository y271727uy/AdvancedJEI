package com.y271727uy.advancedjei.input;

import com.mojang.blaze3d.platform.InputConstants;
import com.y271727uy.advancedjei.AdvancedJEI;
import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeScreen;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

@Mod.EventBusSubscriber(modid = AdvancedJEI.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class AdvancedKeys {
    private enum Context implements IKeyConflictContext {
        TREE, OVERLAY, GROUP;

        @Override public boolean isActive() {
            var screen = Minecraft.getInstance().screen;
            return screen != null && (screen instanceof RecipeTreeScreen) == (this == TREE);
        }

        @Override public boolean conflicts(IKeyConflictContext other) {
            return other == this || other == net.minecraftforge.client.settings.KeyConflictContext.GUI
                || other == net.minecraftforge.client.settings.KeyConflictContext.UNIVERSAL;
        }
    }

    public static final Binding CHAIN = new Binding("create_chain", Context.OVERLAY, KeyModifier.CONTROL,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_A);
    public static final Binding CENTER = new Binding("center_tree", Context.TREE, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_R);
    public static final Binding CLEAR = new Binding("clear_tree", Context.TREE, KeyModifier.CONTROL,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_C);
    public static final Binding FOLD_COMPLETE = new Binding("tree_fold_complete", Context.TREE, KeyModifier.CONTROL,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_1);
    public static final Binding SHOW_MISSING = new Binding("tree_show_missing", Context.TREE, KeyModifier.CONTROL,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_2);
    public static final Binding EXPAND_ALL = new Binding("tree_expand_all", Context.TREE, KeyModifier.CONTROL,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_3);
    public static final Binding MERGE_LOCAL = new Binding("tree_merge_local", Context.TREE, KeyModifier.CONTROL,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_4);
    public static final Binding CRAFT = mouse("craftItems", KeyModifier.CONTROL, GLFW.GLFW_MOUSE_BUTTON_LEFT);
    public static final Binding FOLD = mouse("fold_recipe", KeyModifier.ALT, GLFW.GLFW_MOUSE_BUTTON_LEFT);
    public static final Binding REMOVE = mouse("remove_recipe", KeyModifier.ALT, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
    public static final Binding GROUP_TREE = group("group_tree", KeyModifier.CONTROL, GLFW.GLFW_MOUSE_BUTTON_LEFT);
    public static final Binding GROUP_DELETE = group("group_delete", KeyModifier.CONTROL, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
    public static final Binding GROUP_FOLD = group("group_fold", KeyModifier.ALT, GLFW.GLFW_MOUSE_BUTTON_LEFT);
    public static final Binding CHESS = keyboard("open_chess", GLFW.GLFW_KEY_G);
    public static final Binding RESET = keyboard("reset_chess", GLFW.GLFW_KEY_R);
    public static final Binding INVITE = keyboard("invite_chess", GLFW.GLFW_KEY_I);
    public static final Binding ACCEPT = keyboard("accept_chess", GLFW.GLFW_KEY_ENTER);

    private static Binding keyboard(String name, int code) {
        return new Binding(name, Context.OVERLAY, KeyModifier.NONE, InputConstants.Type.KEYSYM, code);
    }

    private static Binding mouse(String name, KeyModifier modifier, int button) {
        return new Binding(name, Context.OVERLAY, modifier, InputConstants.Type.MOUSE, button);
    }

    private static Binding group(String name, KeyModifier modifier, int button) {
        return new Binding(name, Context.GROUP, modifier, InputConstants.Type.MOUSE, button);
    }

    @SubscribeEvent
    public static void register(RegisterKeyMappingsEvent event) {
        for (var binding : new Binding[]{CHAIN, CENTER, CLEAR, FOLD_COMPLETE, SHOW_MISSING, EXPAND_ALL, MERGE_LOCAL,
            CRAFT, FOLD, REMOVE,
            GROUP_TREE, GROUP_DELETE, GROUP_FOLD, CHESS, RESET, INVITE, ACCEPT}) {
            event.register(binding);
        }
    }

    public static boolean typing(Screen screen) {
        var runtime = com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin.getJeiRuntime();
        return (runtime != null && runtime.getIngredientListOverlay().hasKeyboardFocus())
            || (screen != null && screen.getFocused() instanceof net.minecraft.client.gui.components.EditBox);
    }

    public static final class Binding extends KeyMapping {
        private Binding(String name, Context context, KeyModifier modifier, InputConstants.Type type, int code) {
            super("key.advancedjei." + name, context, modifier, type.getOrCreate(code), "key.categories.advancedjei");
        }

        // Forge persists one modifier. Preserve the legacy double modifier only for the original defaults.
        private boolean extraShift() {
            return (this == CHAIN || this == GROUP_TREE || this == GROUP_DELETE) && isDefault();
        }

        @Override public Component getTranslatedKeyMessage() {
            if (!extraShift()) return super.getTranslatedKeyMessage();
            return KeyModifier.CONTROL.getCombinedName(getKey(),
                () -> KeyModifier.SHIFT.getCombinedName(getKey(), getKey()::getDisplayName));
        }

        public boolean pressed(InputConstants.Key key) {
            if (isUnbound() || !getKey().equals(key) || !getKeyConflictContext().isActive()) return false;
            var modifier = getKeyModifier();
            return Screen.hasControlDown() == (modifier == KeyModifier.CONTROL || KeyModifier.CONTROL.matches(key))
                && Screen.hasShiftDown() == (modifier == KeyModifier.SHIFT || extraShift() || KeyModifier.SHIFT.matches(key))
                && Screen.hasAltDown() == (modifier == KeyModifier.ALT || KeyModifier.ALT.matches(key));
        }
    }
}
