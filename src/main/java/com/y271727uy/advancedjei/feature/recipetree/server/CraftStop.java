package com.y271727uy.advancedjei.feature.recipetree.server;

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

    public String key() { return "advancedjei.chain.stop." + name().toLowerCase(java.util.Locale.ROOT); }
}
