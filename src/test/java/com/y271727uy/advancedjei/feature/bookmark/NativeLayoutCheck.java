package com.y271727uy.advancedjei.feature.bookmark;

import com.y271727uy.advancedjei.feature.recipetree.core.storage.AsyncFileWriter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Run directly with Java 17 and Gson. No game classes needed. */
public final class NativeLayoutCheck {
    public static void main(String[] args) throws Exception {
        checkTargets();
        Path directory = Files.createTempDirectory("native-layout-check-");
        Path file = directory.resolve("layout.json");
        try {
            checkOrder(file);
            checkRecovery(file);
            System.out.println("NativeLayout checks passed");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(directory);
        }
    }

    private static void checkTargets() throws Exception {
        Path dir = Files.createTempDirectory("bookmark-target-");
        Path file = dir.resolve("layout.json");
        try {
            var layout = NativeLayout.load(file);
            String table = "recipe|minecraft:crafting|minecraft:crafting_table";
            String planks = "recipe|minecraft:crafting|minecraft:birch_planks";
            String group = layout.create(List.of(table, "item|stick", planks));
            java.util.function.Predicate<String> usable = key -> key.startsWith("recipe|");
            eq(table, layout.nextTarget(group, usable));
            layout.target(group, table);
            eq(planks, layout.nextTarget(group, usable));
            layout.target(group, planks);
            layout.toggleFold(group);
            eq(table, NativeLayout.load(file).nextTarget(group, usable));
            eq(planks, layout.nextTarget(group, planks::equals));
            eq("", layout.nextTarget(group, key -> false));
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }

    private static void checkOrder(Path file) throws Exception {
        var layout = NativeLayout.load(file);
        var live = List.of("a", "b", "c", "d", "e", "f");
        eq(0L, layout.revision());
        eq("", layout.create(List.of("")));
        eq(false, layout.customOrder());
        layout.syncOrder(List.of("c", "d"));
        eq(List.of("b", "c", "d"), layout.order(List.of("b", "c", "d")));
        layout.forget("c");
        eq(List.of("b", "d"), layout.members(""));
        eq(live, layout.order(live));
        layout.move(List.of("a"), "", "b");
        eq(0L, layout.revision());
        eq(false, Files.exists(file));
        layout.move(List.of("a"), "", "d");
        eq(1L, layout.revision());
        eq(true, layout.customOrder());
        eq(List.of("b", "c", "a", "d", "e", "f"), layout.order(live));
        layout.move(List.of("d", "d", ""), "", "b");
        eq(List.of("d", "b", "c", "a", "e", "f"), layout.members(""));
        String first = layout.create(List.of("b", "a", "b", "f"));
        String second = layout.create(List.of("c", "e"));
        var order = layout.order(live);
        eq(List.of("d", "b", "a", "f", "c", "e"), order);
        long unchanged = layout.revision();
        eq(List.of("b", "a", "f"), layout.range(order, "b", "a", "f", "f", first));
        eq(List.of("b", "a", "f"), layout.range(order, "f", "f", "b", "a", first));
        eq(List.of("d"), layout.range(order, "d", "d", "c", "e", ""));
        eq(List.of(), layout.range(order, "d", "d", "c", "gone", ""));
        eq(unchanged, layout.revision());
        layout.move(List.of("b"), first, "");
        eq(List.of("a", "f", "b"), layout.members(first));
        layout.move(List.of("b"), first, "a");
        eq(List.of("b", "a", "f"), layout.members(first));
        layout.moveGroup(first, "");
        eq(List.of(second, first), layout.groups());
        layout.moveGroup(first, second);
        eq(List.of(first, second), layout.groups());
        layout.toggleFold(first);
        layout.target(first, "a");
        layout.chain(first, "制作组");
        long revision = layout.revision();
        eq(List.of("d", "b", "a", "f", "c", "e"), layout.order(live));
        eq(List.of("b", "f", "c"), layout.order(List.of("f", "b", "c", "c")));
        layout.move(List.of("a"), first, "a");
        layout.move(List.of("b"), first, "a");
        layout.move(List.of("a"), second, "missing");
        layout.move(List.of("a"), "missing", "");
        layout.moveGroup(first, second);
        layout.moveGroup(second, second);
        layout.target(first, "e");
        layout.chain(first, "制作组");
        layout.dissolve("");
        layout.forget("missing");
        eq(revision, layout.revision());
        layout = NativeLayout.load(file);
        eq(revision, layout.revision());
        eq(List.of("d", "b", "a", "f", "c", "e"), layout.order(live));
        eq(true, layout.collapsed(first));
        eq("a", layout.target(first));
        eq("制作组", layout.chain(first));
        layout.move(List.of("f", "a", "f"), second, "e");
        eq(revision + 1, layout.revision());
        eq(List.of("c", "f", "a", "e"), layout.members(second));
        eq(second, layout.groupOf("a"));
        eq("", layout.target(first));
        layout.move(List.of("b"), "", "d");
        eq(List.of(second), layout.groups());
        eq("", layout.chain(first));
        eq(false, layout.collapsed(first));
        layout.dissolve(second);
        eq(List.of(), layout.groups());
        eq(List.of("b", "d", "c", "f", "a", "e"), NativeLayout.load(file).order(live));
        String group = layout.create(List.of("e"));
        layout.forget("e");
        eq(List.of(), layout.groups());
        eq(List.of(), layout.members(group));
        layout.forget("c");
        eq(List.of("b", "d", "f", "a", "c", "e"), NativeLayout.load(file).order(live));
    }

    private static void checkRecovery(Path file) throws Exception {
        // A layout saved by an earlier check would otherwise replace the file below.
        AsyncFileWriter.flush();
        Files.writeString(file, """
            {"version":1,"ungrouped":["x","b","x"],"groups":[
              {"id":"g","members":["a","a","b"]},
              {"id":"duplicate","members":["b"]},
              {"id":"empty","members":[]}]}
            """);
        var layout = NativeLayout.load(file);
        eq(List.of("g"), layout.groups());
        eq(List.of("x", "a", "b"), layout.order(List.of("b", "a", "x")));
        for (String invalid : List.of("{broken", "null", "{\"version\":77,\"groups\":[],\"ungrouped\":[]}")) {
            Files.writeString(file, invalid);
            layout = NativeLayout.load(file);
            String id = layout.create(List.of("item"));
            eq(id, layout.groupOf("item"));
            eq(invalid, Files.readString(file));
        }
    }

    private static void eq(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
