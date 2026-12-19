package com.y271727uy.advancedjei.feature.bookmark;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.y271727uy.advancedjei.feature.recipetree.core.storage.AsyncFileWriter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Client-thread layout of stable JEI bookmark keys. Missing keys keep their slots until forgotten. */
public final class NativeLayout {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int VERSION = 1;
    private static final System.Logger LOG = System.getLogger(NativeLayout.class.getName());

    private record Group(String id, List<String> members, boolean collapsed, String chain, String target) {
        Group {
            members = List.copyOf(members);
            chain = chain == null ? "" : chain;
            target = target != null && members.contains(target) ? target : "";
        }
    }
    private record Saved(int version, long revision, List<String> ungrouped, List<Group> groups) {}

    private final Path file;
    private boolean writable = true;
    private long revision;
    private List<String> ungrouped = List.of();
    private List<Group> groups = List.of();
    private final Map<String, Group> byId = new HashMap<>();
    private final Map<String, String> owners = new HashMap<>();

    private NativeLayout(Path file) {
        this.file = file.toAbsolutePath();
    }

    public static NativeLayout load(Path file) {
        AsyncFileWriter.flush();
        var layout = new NativeLayout(file);
        try {
            if (Files.notExists(file)) return layout;
            Saved saved = GSON.fromJson(Files.readString(file), Saved.class);
            if (saved == null || saved.version != VERSION || saved.groups == null || saved.ungrouped == null
                    || saved.revision < 0 || saved.revision == Long.MAX_VALUE) {
                throw new IOException("Invalid or unsupported bookmark layout");
            }
            // Prefer explicit memberships to loose keys. First occurrence wins across groups.
            Set<String> ids = new HashSet<>(), seen = new HashSet<>();
            List<Group> restored = new ArrayList<>();
            for (Group group : saved.groups) {
                if (group.id == null || group.id.isEmpty() || !ids.add(group.id)) {
                    throw new IOException("Invalid or duplicate bookmark group ID");
                }
                var keys = group.members.stream().filter(k -> !k.isEmpty() && seen.add(k)).toList();
                if (!keys.isEmpty()) restored.add(new Group(group.id, keys, group.collapsed, group.chain, group.target));
            }
            layout.ungrouped = saved.ungrouped.stream().filter(k -> !k.isEmpty() && seen.add(k)).toList();
            layout.groups = List.copyOf(restored);
            layout.revision = saved.revision;
            layout.index();
        } catch (IOException | RuntimeException error) {
            layout.writable = false;
            LOG.log(System.Logger.Level.WARNING, "Preserving unreadable layout {0}: {1}", file, error.getMessage());
        }
        return layout;
    }

    public long revision() { return revision; }
    public List<String> groups() { return groups.stream().map(Group::id).toList(); }
    public String groupOf(String key) { return owners.getOrDefault(key, ""); }
    public List<String> members(String group) {
        if ("".equals(group)) return ungrouped;
        Group found = byId.get(group);
        return found == null ? List.of() : found.members;
    }
    public boolean collapsed(String group) {
        Group found = byId.get(group);
        return found != null && found.collapsed;
    }
    public String chain(String group) {
        Group found = byId.get(group);
        return found == null ? "" : found.chain;
    }
    public String target(String group) {
        Group found = byId.get(group);
        return found == null ? "" : found.target;
    }

    public String nextTarget(String group, java.util.function.Predicate<String> usable) {
        Group g = byId.get(group);
        if (g == null) return "";
        int start = g.members.indexOf(g.target) + 1;
        for (int i = 0; i < g.members.size(); i++) {
            String key = g.members.get((start + i) % g.members.size());
            if (usable.test(key)) return key;
        }
        return "";
    }

    public void target(String group, String key) {
        Group g = byId.get(group);
        if (g != null && ("".equals(key) || group.equals(groupOf(key)))) {
            replace(g, new Group(group, g.members, g.collapsed, g.chain, key));
        }
    }

    public void chain(String group, String chainId) {
        Group g = byId.get(group);
        if (g != null) replace(g, new Group(group, g.members, g.collapsed, chainId, g.target));
    }

    public void toggleFold(String group) {
        Group g = byId.get(group);
        if (g != null) replace(g, new Group(group, g.members, !g.collapsed, g.chain, g.target));
    }

    private void replace(Group old, Group updated) {
        if (old.equals(updated)) return;
        var next = new ArrayList<>(groups);
        next.set(next.indexOf(old), updated);
        commit(ungrouped, next);
    }

    /** Select complete rows in display order, skipping members belonging to other groups. */
    public List<String> range(List<String> visible, String startFirst, String startLast,
                              String endFirst, String endLast, String owner) {
        int a = visible.indexOf(startFirst), b = visible.indexOf(endFirst);
        int x = visible.indexOf(startLast), y = visible.indexOf(endLast);
        if (a < 0 || b < 0 || x < a || y < b) return List.of();
        return visible.subList(Math.min(a, b), Math.max(x, y) + 1).stream()
            .filter(key -> owner.equals(owners.get(key))).toList();
    }

    public String create(List<String> keys) {
        var moving = unique(keys);
        if (moving.isEmpty()) return "";
        String id = UUID.randomUUID().toString();
        relocate(moving, id, "");
        return id;
    }

    public void move(List<String> keys, String group, String beforeKey) {
        if (!"".equals(group) && !byId.containsKey(group)) return;
        var moving = unique(keys);
        if (moving.isEmpty() || moving.contains(beforeKey)) return;
        if (!"".equals(beforeKey) && !group.equals(owners.get(beforeKey))) return;
        relocate(moving, group, beforeKey);
    }

    /** Null destination is internal to forget. The empty ID denotes the ungrouped area. */
    private void relocate(Set<String> moving, String destination, String before) {
        var loose = new ArrayList<>(ungrouped);
        loose.removeIf(moving::contains);
        if ("".equals(destination)) loose.addAll(before.isEmpty() ? loose.size() : loose.indexOf(before), moving);
        List<Group> next = new ArrayList<>();
        for (Group g : groups) {
            var members = new ArrayList<>(g.members);
            members.removeIf(moving::contains);
            if (g.id.equals(destination)) members.addAll(before.isEmpty() ? members.size() : members.indexOf(before), moving);
            if (!members.isEmpty()) next.add(new Group(g.id, members, g.collapsed, g.chain, g.target));
        }
        if (destination != null && !destination.isEmpty() && !byId.containsKey(destination)) {
            next.add(new Group(destination, List.copyOf(moving), false, "", ""));
        }
        commit(loose, next);
    }

    public void moveGroup(String group, String beforeGroup) {
        Group moving = byId.get(group);
        if (moving == null || group.equals(beforeGroup)) return;
        Group anchor = byId.get(beforeGroup);
        if (anchor == null && !"".equals(beforeGroup)) return;
        var next = new ArrayList<>(groups);
        next.remove(moving);
        next.add(anchor == null ? next.size() : next.indexOf(anchor), moving);
        commit(ungrouped, next);
    }

    public void forget(String key) {
        if (!owners.containsKey(key)) return;
        if (!customOrder()) {
            ungrouped = ungrouped.stream().filter(k -> !k.equals(key)).toList();
            index();
            return;
        }
        relocate(Set.of(key), null, "");
    }

    public void dissolve(String group) {
        Group found = byId.get(group);
        if (found != null) move(found.members, "", "");
    }

    public boolean customOrder() {
        return revision != 0 || !groups.isEmpty();
    }

    public void syncOrder(List<String> liveKeys) {
        sync(unique(liveKeys));
    }

    private void sync(Set<String> live) {
        if (!customOrder()) {
            // Follow JEI's native prepend/append setting until the first explicit edit.
            var current = List.copyOf(live);
            if (!ungrouped.equals(current)) {
                ungrouped = current;
                index();
            }
            return;
        }
        List<String> added = live.stream().filter(k -> !owners.containsKey(k)).toList();
        if (!added.isEmpty()) {
            var next = new ArrayList<>(ungrouped);
            next.addAll(added);
            commit(next, groups);
        }
    }

    /** Returns all live keys, including members currently hidden by folding. */
    public List<String> order(List<String> liveKeys) {
        var live = unique(liveKeys);
        sync(live);
        if (!customOrder()) return ungrouped;
        var result = new ArrayList<String>(live.size());
        for (String key : ungrouped) if (live.contains(key)) result.add(key);
        for (Group group : groups) {
            for (String key : group.members) if (live.contains(key)) result.add(key);
        }
        return List.copyOf(result);
    }

    private static Set<String> unique(List<String> keys) {
        Set<String> result = new LinkedHashSet<>();
        for (String key : keys) if (key != null && !key.isEmpty()) result.add(key);
        return result;
    }

    private void index() {
        byId.clear();
        owners.clear();
        for (String key : ungrouped) owners.put(key, "");
        for (Group group : groups) {
            byId.put(group.id, group);
            for (String key : group.members) owners.put(key, group.id);
        }
    }

    private void commit(List<String> loose, List<Group> next) {
        if (ungrouped.equals(loose) && groups.equals(next)) return;
        ungrouped = List.copyOf(loose);
        groups = List.copyOf(next);
        index();
        revision++;
        if (!writable) return;
        try {
            AsyncFileWriter.writeUtf8(file, GSON.toJson(new Saved(VERSION, revision, ungrouped, groups)));
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.WARNING, "Failed to save layout {0}: {1}", file, error.getMessage());
        }
    }
}
