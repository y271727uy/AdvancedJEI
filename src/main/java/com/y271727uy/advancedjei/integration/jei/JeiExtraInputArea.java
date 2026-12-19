package com.y271727uy.advancedjei.integration.jei;

public interface JeiExtraInputArea {
    boolean jeiPlusPlus$containsExtraInput(double mouseX, double mouseY);

    default boolean jeiPlusPlus$isModalInput() {
        return false;
    }
}
