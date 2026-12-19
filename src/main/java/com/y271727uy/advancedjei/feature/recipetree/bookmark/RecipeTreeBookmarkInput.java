package com.y271727uy.advancedjei.feature.recipetree.bookmark;

import com.y271727uy.advancedjei.input.AdvancedKeys;

import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeChainPanel;
import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeScreen;


import mezz.jei.common.input.IInputTarget;
import mezz.jei.common.input.IInternalKeyMappings;
import mezz.jei.common.input.IMouseOverable;
import mezz.jei.common.input.UserInput;
import mezz.jei.common.input.interaction.IInputInteraction;
import mezz.jei.common.input.interaction.InputAction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class RecipeTreeBookmarkInput implements IInputTarget {
    private final IInputTarget delegate;
    private final RecipeChainPanel chain;
    private final IMouseOverable button;
    private final BooleanSupplier visible;
    private final Consumer<UserInput> onPress;

    public RecipeTreeBookmarkInput(
        IInputTarget delegate, RecipeChainPanel chain, IMouseOverable button,
        BooleanSupplier visible, Consumer<UserInput> onPress
    ) {
        this.delegate = delegate;
        this.chain = chain;
        this.button = button;
        this.visible = visible;
        this.onPress = onPress;
    }

    @Override
    public Optional<IInputInteraction> beginInput(Screen screen, UserInput input, IInternalKeyMappings keyBindings) {
        int key = input.getKey().getValue();
        if (visible.getAsBoolean() && (input.isMouseInput() || !AdvancedKeys.typing(screen))) {
            var group = chain.groupAt(input.getMouseX(), input.getMouseY());
            InputAction click = group == null ? null : chain.action(group, input);
            if (click != null) {
                click = click.when(visible).within((x, y) -> chain.groupAt(x, y) == group);
            }
            if (!input.isMouseInput() || key < 0 || key > 1) {
                if (click != null) return Optional.of(click);
                return delegate.beginInput(screen, input, keyBindings);
            }
            var gesture = chain.nativeDrag.begin(input, click);
            if (gesture.isPresent()) return gesture;
            if (key == 0 && !input.is(keyBindings.getLeftClick())) {
                var fallback = chain.nativeDrag.beginItem(input);
                if (fallback.isPresent()) return fallback;
            }
            if (click != null) return Optional.of(click);
            if (button.containsMouse(input.getMouseX(), input.getMouseY())) {
                return Optional.of(new InputAction(onPress).within(button).when(visible));
            }
        }
        if (screen instanceof RecipeTreeScreen) {
            return Optional.empty();
        }
        return delegate.beginInput(screen, input, keyBindings);
    }

    @Override
    public boolean scroll(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (visible.getAsBoolean() && chain.scroll(mouseX, mouseY, scrollY)) return true;
        return !(Minecraft.getInstance().screen instanceof RecipeTreeScreen)
            && delegate.scroll(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void resetInput() {
        chain.nativeDrag.cancel();
        delegate.resetInput();
    }
}
