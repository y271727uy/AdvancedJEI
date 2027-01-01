package com.y271727uy.advancedjei.api.autocraft;

/**
 * Contract metadata for AdvancedJEI's automatic crafting API.
 * <p>
 * To integrate an external mod, listen to {@link RegisterAutoCraftEvent} on your mod event bus
 * (soft-dependency safe via {@code ModList.get().isLoaded("advancedjei")}). Once setup finishes,
 * all registrations are frozen into an immutable runtime snapshot.
 * <p>
 * Resolution order for an open menu:
 * <ol>
 *   <li>Registered {@link AutoCraftStation}s with {@code priority >= 0} (highest priority first).</li>
 *   <li>Built-in 1x1–3x3 vanilla crafting grids ({@code ResultSlot} + {@code TransientCraftingContainer}).</li>
 *   <li>Registered {@link AutoCraftStation}s with {@code priority < 0} (highest priority first, including
 *       AdvancedJEI's built-in stonecutter, smithing table, and furnace stations at priority {@value #BUILTIN_PRIORITY}).</li>
 * </ol>
 */
public final class AutoCraftApi {
    /** Default priority for external mod stations (checked before built-in fallback stations). */
    public static final int DEFAULT_PRIORITY = 0;

    /** Priority used by AdvancedJEI's built-in non-grid vanilla stations (stonecutter, smithing, furnace). */
    public static final int BUILTIN_PRIORITY = -100;

    private AutoCraftApi() {}

    /**
     * Maximum number of non-empty input slots supported per recipe node (currently supports up to 9x9 grids).
     * Exposed as a method rather than a compile-time constant so future increases apply without recompiling callers.
     */
    public static int maxInputs() {
        return 81;
    }
}
