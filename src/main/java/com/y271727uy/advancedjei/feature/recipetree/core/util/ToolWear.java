package com.y271727uy.advancedjei.feature.recipetree.core.util;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What a craft leaves of an item that is handed back, as far as it can be foretold. Found by asking the item, so it
 * holds for tools of any mod. A {@code damage} of zero means that the item comes back unchanged. Unless {@code certain},
 * it is the most seen for one craft, as with tools that only wear out by chance.
 */
public record ToolWear(int damage, boolean certain) {
    /** Stands for the uses of an item which never wears out. Orders can be larger, so ask {@link #endless} first. */
    public static final long ENDLESS = 1L << 61;
    // Some items only wear out by chance.
    private static final int PROBES = 32;
    private static final int MAX_KNOWN = 512;

    private record Key(Item item, CompoundTag tag) {}

    // Both sides of a single-player game ask.
    private static final Map<Key, Optional<ToolWear>> KNOWN = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, Optional<ToolWear>> eldest) { return size() > MAX_KNOWN; }
    });

    // Data other than the damage which was seen to change in a craft, such as the time of the last use. It does not make
    // the item another one. If it changes with every craft it may be a counter or a charge.
    private record Note(long changed, String value, boolean settled, boolean everyCraft) {}

    private static final int MAX_NOTES = 16;
    private static final Map<Item, Map<List<String>, Note>> NOTES = new ConcurrentHashMap<>();

    /** Compares an item with what a real craft at that game time made of it. */
    public static void observe(ItemStack before, ItemStack after, long time) {
        if (!after.is(before.getItem())) return;
        var changed = new HashSet<List<String>>();
        compare(before.getTag(), after.getTag(), List.of(), changed);
        var notes = NOTES.get(before.getItem());
        if (changed.isEmpty() && notes == null) return;
        if (notes == null) NOTES.put(before.getItem(), notes = new ConcurrentHashMap<>());
        for (var path : changed) if (notes.size() < MAX_NOTES) notes.putIfAbsent(path, new Note(Long.MIN_VALUE, "", false, false));
        notes.replaceAll((path, note) -> changed.contains(path)
            // Twice in one tick, and not just because another tool took over.
            ? new Note(time, value(after, path), note.settled,
                note.everyCraft || note.changed == time && note.value.equals(value(before, path)))
            : note.settled ? note : new Note(note.changed, note.value, true, note.everyCraft));
    }

    private static String value(ItemStack stack, List<String> path) {
        Tag tag = stack.getTag();
        for (String key : path) tag = tag instanceof CompoundTag parent ? parent.get(key) : null;
        return String.valueOf(tag);
    }

    /** Whether crafts with this item can be settled at once: nothing but its damage depends on their number. */
    public static boolean settled(ItemStack stack) {
        var notes = NOTES.get(stack.getItem());
        return notes == null || notes.values().stream().allMatch(note -> note.settled && !note.everyCraft);
    }

    /** Whether the next craft in this same tick tells if a note changes with every craft. */
    public static boolean undecided(ItemStack stack) {
        var notes = NOTES.get(stack.getItem());
        return notes != null && notes.values().stream().anyMatch(note -> !note.settled && !note.everyCraft);
    }

    private static void compare(CompoundTag a, CompoundTag b, List<String> parent, Set<List<String>> changed) {
        var keys = new HashSet<String>();
        if (a != null) keys.addAll(a.getAllKeys());
        if (b != null) keys.addAll(b.getAllKeys());
        for (String key : keys) {
            if (parent.isEmpty() && key.equals(ItemStack.TAG_DAMAGE)) continue;
            Tag left = a == null ? null : a.get(key);
            Tag right = b == null ? null : b.get(key);
            if (Objects.equals(left, right)) continue;
            var path = new ArrayList<>(parent);
            path.add(key);
            // Down to single values, also when the first craft adds a whole compound.
            CompoundTag x = left instanceof CompoundTag tag ? tag : null;
            CompoundTag y = right instanceof CompoundTag tag ? tag : null;
            if ((x != null || y != null) && (x != null || left == null) && (y != null || right == null)) compare(x, y, path, changed);
            else changed.add(List.copyOf(path));
        }
    }

    // Compounds left empty go as well, since the first craft may have added them.
    private static void remove(CompoundTag tag, List<String> path, int depth) {
        String key = path.get(depth);
        if (depth == path.size() - 1) {
            tag.remove(key);
        } else if (tag.get(key) instanceof CompoundTag child) {
            remove(child, path, depth + 1);
            if (child.isEmpty()) tag.remove(key);
        }
    }

    // Expects a copy.
    private static ItemStack withoutNotes(ItemStack stack) {
        var notes = NOTES.get(stack.getItem());
        if (notes == null || stack.getTag() == null) return stack;
        for (var path : notes.keySet()) {
            remove(stack.getTag(), path, 0);
        }
        if (stack.getTag().isEmpty()) stack.setTag(null);
        return stack;
    }

    /** Null if the item is used up or turns into something else. */
    public static ToolWear of(ItemStack stack) {
        if (stack.isEmpty() || !stack.hasCraftingRemainingItem()) return null;
        ItemStack fresh = fresh(stack);
        // Some items add to their data when they are merely asked, so keep the key apart.
        var key = new Key(fresh.getItem(), fresh.getTag() == null ? null : fresh.getTag().copy());
        var known = KNOWN.get(key);
        if (known == null) KNOWN.put(key, known = Optional.ofNullable(probe(fresh)));
        return known.orElse(null);
    }

    private static ToolWear probe(ItemStack fresh) {
        if (!learn(fresh)) return null;
        if (!fresh.isDamageableItem()) {
            return same(fresh, fresh.copy().getCraftingRemainingItem()) ? new ToolWear(0, true) : null;
        }
        boolean certain = EnchantmentHelper.getItemEnchantmentLevel(Enchantments.UNBREAKING, fresh.copy()) == 0;
        int damage = certain ? 0 : 1;
        for (int i = 0; i < PROBES; i++) {
            ItemStack left = fresh.copy().getCraftingRemainingItem();
            if (left.getCount() != 1 || !same(fresh, left)) return null;
            if (i > 0 && left.getDamageValue() != damage) certain = false;
            damage = Math.max(damage, left.getDamageValue());
        }
        // The second use has to cost the same as the first.
        if (certain && damage > 0 && 2L * damage < fresh.getMaxDamage()) {
            ItemStack left = worn(fresh, damage).getCraftingRemainingItem();
            if (!same(fresh, left)) return null;
            certain = left.getDamageValue() == 2 * damage;
        }
        return new ToolWear(damage, certain);
    }

    // Data added by the first use alone does not matter. False if every use changes some, as with a charge.
    private static boolean learn(ItemStack fresh) {
        ItemStack first = fresh.copy().getCraftingRemainingItem();
        if (!first.is(fresh.getItem())) return false;
        var changed = new HashSet<List<String>>();
        ItemStack second = first.copy().getCraftingRemainingItem();
        if (second.is(fresh.getItem())) compare(first.getTag(), second.getTag(), List.of(), changed);
        if (!changed.isEmpty()) return false;
        compare(fresh.getTag(), first.getTag(), List.of(), changed);
        if (changed.isEmpty()) return true;
        var notes = NOTES.computeIfAbsent(fresh.getItem(), item -> new ConcurrentHashMap<>());
        for (var path : changed) if (notes.size() < MAX_NOTES) notes.putIfAbsent(path, new Note(Long.MIN_VALUE, "", true, false));
        return true;
    }

    public boolean endless() { return damage == 0; }

    /** Crafts one item is good for. It may break in the last one. */
    public long uses(ItemStack stack) {
        if (damage == 0) return ENDLESS;
        return Math.max(1, (stack.getMaxDamage() - stack.getDamageValue() + damage - 1L) / damage);
    }

    /** Crafts after which the item is certain to be left. */
    public long safeUses(ItemStack stack) {
        if (!certain) return 0;
        if (damage == 0) return ENDLESS;
        return Math.max(0, (stack.getMaxDamage() - 1L - stack.getDamageValue()) / damage);
    }

    /** One item after so many safe uses. */
    public ItemStack after(ItemStack stack, long uses) {
        return damage == 0 ? stack.copyWithCount(1) : worn(stack, stack.getDamageValue() + Math.toIntExact(damage * uses));
    }

    /** The same item apart from its wear and what crafts note down on it. */
    public static boolean same(ItemStack a, ItemStack b) {
        return a.is(b.getItem()) && ItemStack.isSameItemSameTags(fresh(a), fresh(b));
    }

    public static ItemStack fresh(ItemStack stack) {
        return withoutNotes(stack.isDamageableItem() ? worn(stack, 0) : stack.copyWithCount(1));
    }

    public static ItemStack worn(ItemStack stack, int damage) {
        ItemStack copy = stack.copyWithCount(1);
        copy.setDamageValue(damage);
        return copy;
    }
}
