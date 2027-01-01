package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.api.autocraft.AutoCraftStopReason;

/** Why an order ended. Crafting steps report it as a negative amount. */
public enum CraftStop {
    DONE,
    REFUSED,
    PLAYER,
    MENU,
    CURSOR,
    MISSING,
    TOO_COMPLEX,
    UNSUPPORTED,
    RELOADED,
    INVENTORY_CHANGED,
    NO_SPACE,
    OCCUPIED,
    RECIPE_MISMATCH,
    MACHINE_TIMEOUT,
    ERROR;

    int code() { return -ordinal(); }

    static CraftStop of(int amount) {
        return amount < 0 && -amount < values().length ? values()[-amount] : ERROR;
    }

    static CraftStop fromApi(AutoCraftStopReason reason) {
        if (reason == null) return ERROR;
        return switch (reason) {
            case UNSUPPORTED -> UNSUPPORTED;
            case OCCUPIED -> OCCUPIED;
            case RECIPE_MISMATCH -> RECIPE_MISMATCH;
            case INVENTORY_CHANGED -> INVENTORY_CHANGED;
            case NO_SPACE -> NO_SPACE;
            case CURSOR -> CURSOR;
            case MACHINE_TIMEOUT -> MACHINE_TIMEOUT;
            case ERROR -> ERROR;
        };
    }

    AutoCraftStopReason toApi() {
        return switch (this) {
            case UNSUPPORTED -> AutoCraftStopReason.UNSUPPORTED;
            case OCCUPIED -> AutoCraftStopReason.OCCUPIED;
            case RECIPE_MISMATCH -> AutoCraftStopReason.RECIPE_MISMATCH;
            case INVENTORY_CHANGED -> AutoCraftStopReason.INVENTORY_CHANGED;
            case NO_SPACE -> AutoCraftStopReason.NO_SPACE;
            case CURSOR -> AutoCraftStopReason.CURSOR;
            case MACHINE_TIMEOUT -> AutoCraftStopReason.MACHINE_TIMEOUT;
            default -> AutoCraftStopReason.ERROR;
        };
    }

    public String key() { return "advancedjei.chain.stop." + name().toLowerCase(java.util.Locale.ROOT); }
}
