package com.y271727uy.advancedjei.feature.recipetree.core.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public final class BookmarkGroupFile {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path file;

    private BookmarkGroupFile(Path file) {
        this.file = file;
    }

    public final Map<String, JsonObject> entries = new LinkedHashMap<>();
    public String selectedId = "";
    public boolean legacy;
    private boolean writable = true;

    static BookmarkGroupFile load(Path file) {
        AsyncFileWriter.flush();
        var storage = new BookmarkGroupFile(file);
        try {
            if (Files.notExists(file)) return storage;
            var root = GSON.fromJson(Files.readString(file), JsonObject.class);
            if (root.has("groups")) {
                if (root.has("version") && root.get("version").getAsInt() != 2) {
                    storage.writable = false;
                    return storage;
                }
                storage.selectedId = string(root, "selected");
                for (var entry : root.getAsJsonArray("groups")) {
                    if (entry.isJsonObject()) storage.add(entry.getAsJsonObject());
                }
            } else if (flag(root, "crafting", false)) {
                storage.legacy = true;
                storage.add(root);
            } else if (!root.has("crafting")) {
                storage.writable = false;
            }
        } catch (IOException | RuntimeException ignored) {
            // Do not replace a malformed or unreadable session with an empty one.
            storage.writable = false;
        }
        return storage;
    }

    private void add(JsonObject data) {
        String id = string(data, "id");
        if (id.isBlank() || entries.containsKey(id)) id = UUID.randomUUID().toString();
        data.addProperty("id", id);
        entries.put(id, data);
    }

    /** Snapshot IDs, not an iterator over a map that can change between frames. */
    public ArrayDeque<String> missingGroups(Set<String> known) {
        var order = new ArrayDeque<String>();
        for (String id : entries.keySet()) {
            if (known.contains(id)) continue;
            if (id.equals(selectedId)) order.addFirst(id);
            else order.addLast(id);
        }
        return order;
    }

    /** Respect the current order, including edits that arrived while other groups were being restored. */
    public <T> List<T> mergeGroups(Map<String, T> restored, List<T> live, java.util.function.Function<T, String> id) {
        var combined = new java.util.HashMap<>(restored);
        for (T group : live) combined.put(id.apply(group), group);
        return entries.keySet().stream().map(combined::get).filter(java.util.Objects::nonNull).toList();
    }

    public void save() {
        if (!writable) return;
        try {
            var root = new JsonObject();
            root.addProperty("version", 2);
            root.addProperty("selected", selectedId);
            var groups = new JsonArray();
            entries.values().forEach(groups::add);
            root.add("groups", groups);
            AsyncFileWriter.writeUtf8(file, GSON.toJson(root));
            legacy = false;
        } catch (RuntimeException ignored) {
            // In-memory edits remain available even in a read-only installation.
        }
    }

    static boolean flag(JsonObject data, String key, boolean fallback) {
        return data.has(key) && data.get(key).isJsonPrimitive() ? data.get(key).getAsBoolean() : fallback;
    }

    static String string(JsonObject data, String key) {
        return data.has(key) && data.get(key).isJsonPrimitive() ? data.get(key).getAsString() : "";
    }
}
