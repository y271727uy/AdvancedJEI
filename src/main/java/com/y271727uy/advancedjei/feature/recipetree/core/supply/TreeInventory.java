package com.y271727uy.advancedjei.feature.recipetree.core.supply;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.computatio.api.math.SafeMath;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.CostLedger;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.MutableCost;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.server.AutoCraftRegistry;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.List;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;

public final class TreeInventory {
    private TreeInventory() {
    }

    private record Stock(Object menu, long tick, long tools, Map<String, MutableCost> items,
                         Map<String, Long> totals, Revision revision, List<ItemStack> toolsInStock) {}

    private static Stock stock = empty(0);

    private static Stock empty(long scan) {
        return new Stock(null, Long.MIN_VALUE, 0, Map.of(), Map.of(), new Revision(scan, scan), List.of());
    }

    // A tool can lose durability without changing its JEI key or stack count.
    // These two revisions let tool users observe every scan while other trees
    // can reuse a result across scans with identical supply.
    public record Revision(long scan, long amounts) {
        public boolean matches(Revision previous, boolean checkDurability) {
            return previous != null && (checkDurability ? scan == previous.scan : amounts == previous.amounts);
        }
    }

    public static Revision revision() {
        return current().revision;
    }

    private static boolean sameSupply(Map<String, MutableCost> fresh) {
        if (fresh.size() != stock.items.size()) return false;
        for (var entry : fresh.entrySet()) {
            MutableCost previous = stock.items.get(entry.getKey());
            if (previous == null || !previous.amount.equals(entry.getValue().amount)) return false;
        }
        return true;
    }

    private static long mix64(long value) {
        value = (value + 0x9E3779B97F4A7C15L ^ value >>> 30) * 0xBF58476D1CE4E5B9L;
        value = (value ^ value >>> 27) * 0x94D049BB133111EBL;
        return value ^ value >>> 31;
    }

    private static long toolFingerprint(ItemStack stack) {
        long h = net.minecraft.world.item.Item.getId(stack.getItem());
        h = mix64(h * 31L + stack.getDamageValue());
        h = mix64(h * 31L + stack.getMaxDamage());
        h = mix64(h * 31L + stack.getCount());
        if (stack.hasTag()) {
            h = mix64(h * 31L + stack.getTag().hashCode());
        }
        return h;
    }

    private static final class Scan {
        final Map<String, MutableCost> items = new LinkedHashMap<>();
        long tools;
        final List<ItemStack> toolsInStock = new ArrayList<>();

        void include(ItemStack item) {
            CostLedger.addSupply(items, item, PlannerAmount.of(item.getCount()));
            boolean returned = item.hasCraftingRemainingItem();
            if (item.isDamageableItem() || returned) tools += toolFingerprint(item);
            if (returned) toolsInStock.add(item.copy());
        }
    }

    public static void forEachStack(java.util.function.Consumer<ItemStack> action) {
        var user = net.minecraft.client.Minecraft.getInstance().player;
        if (user == null) return;
        java.util.function.Consumer<ItemStack> accept = item -> {
            if (item != null && !item.isEmpty()) action.accept(item);
        };
        var bag = user.getInventory();
        for (int index = 0; index < bag.getContainerSize(); ++index) accept.accept(bag.getItem(index));

        var open = user.containerMenu;
        if (open == null) return;
        if (open != user.inventoryMenu) {
            for (var cell : open.slots) {
                if (cell.container == bag) continue;
                if (cell.container instanceof net.minecraft.world.inventory.ResultContainer) continue;
                if (!(cell instanceof net.minecraft.world.inventory.FurnaceResultSlot)) accept.accept(cell.getItem());
            }
        }
        AutoCraftRegistry.clientStorages().forEach(provider -> provider.collectStock(user, open, accept::accept));
    }

    public static net.minecraft.world.inventory.AbstractContainerMenu activeMenu() {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        return player == null ? null : player.containerMenu;
    }

    public static void refreshInventory() {
        stock = new Stock(stock.menu, Long.MIN_VALUE, stock.tools, stock.items, stock.totals, stock.revision, stock.toolsInStock);
        CandidateSupply.invalidateContext();
    }

    public static void clear() {
        stock = empty(stock.revision.scan + 1);
    }

    private static Stock current() {
        Object menu = activeMenu();
        long tick = RecipeTree.analysisGameTime();
        if (stock.menu == menu && stock.tick == tick) return stock;

        var scan = new Scan();
        forEachStack(scan::include);
        boolean reuse = stock.tick != Long.MIN_VALUE && stock.menu == menu && sameSupply(scan.items);
        var rev = stock.revision;
        if (!reuse || scan.tools != stock.tools) {
            long next = rev.scan + 1;
            rev = new Revision(next, reuse ? rev.amounts : next);
        }
        var totals = stock.totals;
        if (!reuse) {
            var amounts = new LinkedHashMap<String, Long>();
            scan.items.forEach((key, cost) -> amounts.put(key, cost.amount.longValueSaturated()));
            totals = Map.copyOf(amounts);
        }
        stock = new Stock(menu, tick, scan.tools, scan.items, totals, rev, scan.toolsInStock);
        return stock;
    }

    /** Copy the mutable ledger incrementally from one scan, even if a new tick replaces stock. */
    public static final class Snapshot {
        private final Stock source;
        private final java.util.Iterator<Map.Entry<String, MutableCost>> entries;
        private final Map<String, MutableCost> available = new LinkedHashMap<>();

        public Snapshot() {
            this(current());
        }

        private Snapshot(Stock source) {
            this.source = source;
            this.entries = source.items.entrySet().iterator();
        }

        public static Snapshot of(Collection<ItemStack> stacks) {
            var scan = new Scan();
            if (stacks != null) {
                for (var item : stacks) {
                    if (item != null && !item.isEmpty()) scan.include(item);
                }
            }
            var amounts = new LinkedHashMap<String, Long>();
            scan.items.forEach((key, cost) -> amounts.put(key, cost.amount.longValueSaturated()));
            var rev = new Revision(1, 1);
            return new Snapshot(new Stock(null, 0, scan.tools, scan.items, Map.copyOf(amounts), rev, scan.toolsInStock));
        }

        public boolean copyNext() {
            if (!entries.hasNext()) return false;
            var entry = entries.next();
            var cost = entry.getValue();
            available.put(entry.getKey(), new MutableCost(cost.stack, cost.alternatives, cost.amount));
            return true;
        }

        public Revision revision() { return source.revision; }
        public Map<String, MutableCost> available() { return available; }
        public Map<String, Long> totals() { return source.totals; }
        public List<ItemStack> tools() { return source.toolsInStock; }
    }

    public static Map<String, MutableCost> inventorySnapshot() {
        return copyInventory(current().items);
    }

    public static Map<String, MutableCost> copyInventory(Map<String, MutableCost> source) {
        var result = new LinkedHashMap<String, MutableCost>();
        source.forEach((id, cost) -> result.put(id, new MutableCost(cost.stack, cost.alternatives, cost.amount)));
        return result;
    }

    public static Map<String, Long> inventoryAmounts() {
        return current().totals;
    }

    private static <T> long sum(Collection<ItemStack> options, Map<String, T> stock,
                                java.util.function.ToLongFunction<T> amount) {
        if (stock == null || stock.isEmpty() || options == null) return 0;
        var seen = new HashSet<String>();
        long result = 0;
        for (var item : options) {
            if (item == null || item.isEmpty()) continue;
            String id = IngredientKeys.ingredientKey(item);
            if (!seen.add(id)) continue;
            T entry = stock.get(id);
            if (entry != null) result = SafeMath.saturatingAdd(result, amount.applyAsLong(entry));
        }
        return result;
    }

    public static long inventoryAmount(Collection<ItemStack> options, Map<String, Long> stock) {
        return sum(options, stock, Long::longValue);
    }

    public static long inventoryAmountFromCosts(Collection<ItemStack> options, Map<String, MutableCost> ledger) {
        return sum(options, ledger, cost -> cost.amount.longValueSaturated());
    }

    public static Map<String, Long> playerInventoryAmounts() {
        return inventoryAmounts();
    }

    public static long inventoryAmount(ItemStack wanted) {
        if (wanted == null || wanted.isEmpty()) {
            return 0L;
        }
        return inventoryAmounts().getOrDefault(IngredientKeys.ingredientKey(wanted), 0L);
    }

    public static long inventoryAmount(Collection<ItemStack> alternatives) {
        return inventoryAmount(alternatives, inventoryAmounts());
    }
}
