package com.y271727uy.advancedjei.api.autocraft;

import net.minecraft.world.item.crafting.Recipe;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import java.util.function.Function;

/**
 * Setup-time registration sink exposed through {@link RegisterAutoCraftEvent}.
 * Registrations are only accepted during mod setup and frozen into an immutable
 * snapshot once setup completes.
 */
@ApiStatus.NonExtendable
public interface AutoCraftRegistrar {
    /** Registers a station at {@link AutoCraftApi#DEFAULT_PRIORITY}. */
    default void registerStation(AutoCraftStation<?> station) {
        registerStation(station, AutoCraftApi.DEFAULT_PRIORITY);
    }

    /**
     * Registers a station with an explicit priority.
     * Higher priorities are matched first; priorities {@code >= 0} take precedence over
     * built-in crafting grid detection.
     */
    void registerStation(AutoCraftStation<?> station, int priority);

    /** Registers an additional server-side material storage provider. */
    void registerStorage(AutoCraftStorageProvider provider);

    /** Registers an optional client-side storage provider for recipe tree stock display. */
    void registerClientStorage(AutoCraftClientStorageProvider provider);

    /** Registers an unwrapper that extracts a {@link Recipe} from a custom JEI recipe wrapper. */
    void registerRecipeUnwrapper(Function<Object, @Nullable Recipe<?>> unwrapper);
}
