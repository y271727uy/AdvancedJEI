package com.y271727uy.advancedjei.api.autocraft;

/**
 * Reason an automatic crafting step stopped early.
 */
public enum AutoCraftStopReason {
    /** The open menu or recipe is not supported by this station. */
    UNSUPPORTED,
    /** One or more machine input/output slots are already occupied. */
    OCCUPIED,
    /** The placed inputs did not produce the planned recipe or output. */
    RECIPE_MISMATCH,
    /** Required materials are no longer available in the expected state. */
    INVENTORY_CHANGED,
    /** The player's inventory cannot hold the crafted output. */
    NO_SPACE,
    /** The player is currently holding an item on the cursor. */
    CURSOR,
    /** A timed machine failed to finish within its timeout (e.g., out of fuel). */
    MACHINE_TIMEOUT,
    /** An unexpected error prevented execution. */
    ERROR
}
