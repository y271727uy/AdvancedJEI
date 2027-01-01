package com.y271727uy.advancedjei.config;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.mojang.logging.LogUtils;
import com.y271727uy.advancedjei.AdvancedJEI;
import net.mezzdev.config.api.Configs;
import net.mezzdev.config.api.IConfigRegistration;
import net.mezzdev.config.api.migration.IConfigMigrationContext;
import net.mezzdev.config.api.schema.builder.IConfigCategoryBuilder;
import net.mezzdev.config.api.schema.builder.IConfigSchemaBuilder;
import net.mezzdev.config.api.value.IConfigValue;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

public final class Config {
    public static final String RECIPE_DEFAULTS = "recipe_defaults.json";
    public static final String RECIPE_TREE_SESSION = "recipe_tree_session.json";

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Path CLIENT_FILE = directory().resolve("config.ini");
    private static final String LOCALIZATION_PREFIX = "config.advancedjei";
    private static final IConfigRegistration REGISTRATION = Configs.forMod(AdvancedJEI.MODID);
    private static final IConfigSchemaBuilder BUILDER = REGISTRATION.createClientSchemaBuilder(
        CLIENT_FILE,
        LOCALIZATION_PREFIX
    );
    private static final IConfigCategoryBuilder RECIPE_TREE = BUILDER.addCategory("recipeTree");

    public static final IConfigValue<Boolean> RECIPE_TREE_ENABLED =
        RECIPE_TREE.addBoolean("recipeTreeEnabled", true).build();
    public static final IConfigValue<Integer> TREE_MAX_DEPTH =
        RECIPE_TREE.addInteger("maxDepth", 32, 1, 64).build();
    public static final IConfigValue<Integer> TREE_MAX_NODES =
        RECIPE_TREE.addInteger("maxNodes", 4096, 2, 16384).build();
    public static final IConfigValue<Integer> REGION_DISTANCE =
        RECIPE_TREE.addInteger("regionDistance", 8, 1, 16).build();
    public static final IConfigValue<Integer> REGION_LEVELS =
        RECIPE_TREE.addInteger("regionLevels", 4, 0, 8).build();
    public static final IConfigValue<Integer> REGION_PARENTS =
        RECIPE_TREE.addInteger("regionParents", 8, 4, 16).build();
    public static final IConfigValue<List<String>> DISABLED_RECIPE_TYPES =
        RECIPE_TREE.addStringList("disabledRecipeTypes", List.of()).build();
    public static final IConfigValue<Boolean> AUTO_EXPAND_CRAFTING =
        RECIPE_TREE.addBoolean("autoExpandCrafting", true).build();
    public static final IConfigValue<Boolean> AUTOMATIC_CRAFTING_ENABLED =
        RECIPE_TREE.addBoolean("automaticCraftingEnabled", true).build();

    static {
        importLegacyFiles();
        BUILDER.setLegacyMigration(
            List.of(directory().resolve("config.toml"), FMLPaths.CONFIGDIR.get().resolve(AdvancedJEI.MODID + "-client.toml")),
            Config::migrateForgeConfig
        );
        BUILDER.build();
    }

    private static void migrateForgeConfig(Path legacyPath, IConfigMigrationContext context) throws Exception {
        if (!Files.isRegularFile(legacyPath)) {
            return;
        }
        try (CommentedFileConfig legacy = CommentedFileConfig.builder(legacyPath, TomlFormat.instance()).build()) {
            legacy.load();
            migrateBoolean(legacy, context, "recipeTreeEnabled", RECIPE_TREE_ENABLED);
            migrateStringList(legacy, context, "disabledRecipeTypes", DISABLED_RECIPE_TYPES);
            migrateBoolean(legacy, context, "automaticCraftingEnabled", AUTOMATIC_CRAFTING_ENABLED);
        }
    }

    private static void migrateBoolean(
        CommentedFileConfig legacy,
        IConfigMigrationContext context,
        String key,
        IConfigValue<Boolean> destination
    ) {
        if (!legacy.contains(key)) {
            return;
        }
        Object value = legacy.get(key);
        if (value instanceof Boolean bool) {
            context.set(destination, bool);
        } else {
            context.rejectValue("Ignored invalid boolean in legacy config: " + key);
        }
    }

    private static void migrateStringList(
        CommentedFileConfig legacy,
        IConfigMigrationContext context,
        String key,
        IConfigValue<List<String>> destination
    ) {
        if (!legacy.contains(key)) {
            return;
        }
        Object value = legacy.get(key);
        if (value instanceof List<?> list && list.stream().allMatch(String.class::isInstance)) {
            context.set(destination, list.stream().map(String.class::cast).toList());
        } else {
            context.rejectValue("Ignored invalid string list in legacy config: " + key);
        }
    }

    public static boolean isRecipeTypeDisabled(ResourceLocation recipeType) {
        if (recipeType == null) {
            return false;
        }
        String id = recipeType.toString();
        for (String configured : DISABLED_RECIPE_TYPES.get()) {
            if (configured != null && configured.trim().equalsIgnoreCase(id)) {
                return true;
            }
        }
        return false;
    }

    public static void register() {
    }

    public static Path directory() {
        return FMLPaths.CONFIGDIR.get().resolve(AdvancedJEI.MODID);
    }

    private static void importLegacyFiles() {
        Path directory = directory();
        Path previousClientFile = directory.resolve("client").resolve(AdvancedJEI.MODID + "-client.json");
        Path legacyDirectory = FMLPaths.CONFIGDIR.get().resolve("jei_plus_plus");
        Path legacyDefaults = legacyDirectory.resolve(RECIPE_DEFAULTS);
        Path legacySession = legacyDirectory.resolve(RECIPE_TREE_SESSION);
        Path marker = directory.resolve(".legacy-files-imported");
        try {
            copyIfMissing(directory.resolve("config.json"), CLIENT_FILE);
            copyIfMissing(previousClientFile, CLIENT_FILE);
            if (Files.exists(marker) || !(Files.isRegularFile(legacyDefaults) || Files.isRegularFile(legacySession))) {
                return;
            }
            copyIfMissing(legacyDefaults, directory.resolve(RECIPE_DEFAULTS));
            copyIfMissing(legacySession, directory.resolve(RECIPE_TREE_SESSION));
            Files.createFile(marker);
        } catch (FileAlreadyExistsException ignored) {
        } catch (IOException exception) {
            LOGGER.warn("Could not import legacy Advanced JEI configuration into {}", directory, exception);
        }
    }

    private static void copyIfMissing(Path source, Path destination) throws IOException {
        if (!Files.isRegularFile(source) || Files.exists(destination)) {
            return;
        }
        Files.createDirectories(destination.getParent());
        Path temporary = Files.createTempFile(destination.getParent(), ".config-import-", ".tmp");
        try {
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temporary, destination);
        } catch (FileAlreadyExistsException ignored) {
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private Config() {
    }
}
