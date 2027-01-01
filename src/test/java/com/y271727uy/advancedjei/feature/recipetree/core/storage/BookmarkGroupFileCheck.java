package com.y271727uy.advancedjei.feature.recipetree.core.storage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Standalone regression check. Only Gson and BookmarkGroupFile are required. */
public final class BookmarkGroupFileCheck {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("advancedjei-bookmarks-");
        Path file = dir.resolve("session.json");
        try {
            Files.writeString(file, "{\"crafting\":true,\"recipe\":\"piston\",\"batches\":3}");
            var legacy = BookmarkGroupFile.load(file);
            check(legacy.legacy && legacy.entries.size() == 1, "legacy import");
            String id = legacy.entries.keySet().iterator().next();
            var second = legacy.entries.get(id).deepCopy();
            second.addProperty("id", "second");
            second.addProperty("manual", true);
            second.addProperty("recipe", "missing:machine");
            legacy.entries.put("second", second);
            legacy.selectedId = "second";
            legacy.save();
            var restored = BookmarkGroupFile.load(file);
            check(!restored.legacy && restored.selectedId.equals("second"), "selection");
            check(List.copyOf(restored.entries.keySet()).equals(List.of(id, "second")), "order and stable IDs");
            check(restored.entries.get("second").equals(second), "unknown recipe preserved");
            check(restored.entries.get(id).get("batches").getAsInt() == 3, "legacy batches");
            restored.entries.remove(id);
            restored.save();
            check(BookmarkGroupFile.load(file).entries.size() == 1, "remove one group");
            Files.writeString(file, "{\"groups\":[{\"id\":\"a\"},{\"id\":\"a\"},{}]}");
            check(BookmarkGroupFile.load(file).entries.size() == 3, "duplicate IDs");
            for (String original : List.of("{broken", "{\"groups\":[],\"version\":99}")) {
                Files.writeString(file, original);
                BookmarkGroupFile.load(file).save();
                check(Files.readString(file).equals(original), "preserve unreadable or future files");
            }
            System.out.println("Bookmark group storage checks passed");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }

    private static void check(boolean result, String name) {
        if (!result) throw new AssertionError(name);
    }
}
