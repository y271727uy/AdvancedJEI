package com.y271727uy.advancedjei.api.autocraft;

import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.fml.event.IModBusEvent;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import java.util.Objects;
import java.util.function.Function;

/**
 * Mod-bus event posted by AdvancedJEI during common setup so external mods can register
 * automatic crafting stations, storage providers, and JEI recipe unwrappers.
 * <p>
 * All registrations made during this event are frozen into an immutable runtime snapshot
 * immediately after the event completes.
 */
public final class RegisterAutoCraftEvent extends Event implements IModBusEvent {
    private final AutoCraftRegistrar registrar;

    @ApiStatus.Internal
    public RegisterAutoCraftEvent(AutoCraftRegistrar registrar) {
        this.registrar = Objects.requireNonNull(registrar, "registrar");
    }

    public void registerStation(AutoCraftStation<?> station) {
        registrar.registerStation(Objects.requireNonNull(station, "station"));
    }

    public void registerStation(AutoCraftStation<?> station, int priority) {
        registrar.registerStation(Objects.requireNonNull(station, "station"), priority);
    }

    public void registerStorage(AutoCraftStorageProvider provider) {
        registrar.registerStorage(Objects.requireNonNull(provider, "provider"));
    }

    public void registerClientStorage(AutoCraftClientStorageProvider provider) {
        registrar.registerClientStorage(Objects.requireNonNull(provider, "provider"));
    }

    public void registerRecipeUnwrapper(Function<Object, @Nullable Recipe<?>> unwrapper) {
        registrar.registerRecipeUnwrapper(Objects.requireNonNull(unwrapper, "unwrapper"));
    }
}
