package com.y271727uy.advancedjei.integration.jei;

public interface JeiExtraInputArea {
    boolean advancedjei$containsExtraInput(double mouseX, double mouseY);

    default boolean advancedjei$isModalInput() {
        return false;
    }
}
