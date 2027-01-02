package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Analysis;
import com.y271727uy.advancedjei.feature.recipetree.core.supply.CandidateSupply;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTreeNode;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeStats.Entry;
import com.y271727uy.advancedjei.feature.recipetree.ui.RecipeTreeStats.Section;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

final class RecipeTreeStatsPanel {
    private static final int STEP = 20, TOP = 44;
    private static final int BLUE = 0xFF92D6FF, WHITE = 0xFFFFFFFF;
    private static final EnumSet<Section> enabled = EnumSet.allOf(Section.class);
    private static boolean open = false;
    private record Slot(Section section, String key, Entry entry) {}

    private final List<List<Slot>> rows = new ArrayList<>();
    private final OutputChances outputChances;
    private final Map<String, List<Component>> chanceLines = new HashMap<>();
    private RecipeTreeStats stats;
    private Analysis lastAnalysis;
    private Entry inspected;
    private CandidateSupply.BlockedExample blocked;
    private boolean settings, inventory;
    private int width, left, right, bottom, capacity, scroll;
    private int grab = -1;
    private String selected;
    private int cursor;

    RecipeTreeStatsPanel(OutputChances outputChances) {
        this.outputChances = outputChances;
    }

    // Both totals use the same ingredient key. Only inspect sources of visible entries.
    private List<Component> chances(Slot slot) {
        if (slot.section() != Section.OUTPUTS && slot.section() != Section.LEFTOVERS) return List.of();
        String key = slot.key();
        var cached = chanceLines.get(key);
        if (cached != null) return cached;
        var lines = new LinkedHashSet<Component>();
        boolean ready = true;
        for (var recipe : stats.outputSources.getOrDefault(key, Set.of())) {
            for (var hint : outputChances.get(recipe)) {
                if (key.equals(hint.key())) lines.add(hint.line());
            }
            ready &= outputChances.ready(recipe);
        }
        var result = List.copyOf(lines);
        if (ready) chanceLines.put(key, result);
        return result;
    }

    void resize(int width, int height) {
        this.width = width;
        right = width - 4;
        left = right - Math.min(174, Math.max(128, width / 3));
        bottom = height - 23;
        capacity = Math.max(1, (bottom - TOP - 20) / STEP);
        grab = -1;
    }

    boolean isOpen() {
        return open;
    }

    void toggle(Runnable refit) {
        open = !open;
        selected = null;
        settings = false;
        scroll = 0;
        release();
        refit.run();
    }

    int canvasWidth() {
        return open ? left : width;
    }

    void refresh(RecipeTree tree, Analysis analysis) {
        if (!open) return;
        if (stats == null || lastAnalysis != analysis) {
            stats = new RecipeTreeStats(tree, analysis);
            chanceLines.clear();
            lastAnalysis = analysis;
        }
        inventory = tree.craftingMode();
        if (selected != null && !stats.matches.containsKey(selected)) selected = null;
        if (selected != null) cursor = Math.min(cursor, stats.matches.get(selected).size() - 1);
        layout();
    }

    boolean overMode(double x, double y) {
        return open && y >= 4 && y < 22 && x >= right - 56 && x < right - 18;
    }

    boolean contains(double x, double y) {
        return open && x >= left && x < right && y >= 4 && y < bottom;
    }

    private int overflow() {
        return Math.max(0, rows.size() - capacity);
    }

    boolean scroll(double x, double y, double delta) {
        if (!contains(x, y)) return false;
        scroll = Math.max(0, Math.min(overflow(), scroll - (int) Math.signum(delta)));
        return true;
    }

    private int thumbHeight() {
        return Math.max(8, capacity * STEP * capacity / Math.max(capacity, rows.size()));
    }

    private int thumbY() {
        return TOP + (int) ((long) scroll * (capacity * STEP - thumbHeight()) / Math.max(1, overflow()));
    }

    boolean drag(double y) {
        if (grab < 0) return false;
        double fraction = (y - TOP - grab) / Math.max(1, capacity * STEP - thumbHeight());
        scroll = (int) Math.round(Math.max(0, Math.min(1, fraction)) * overflow());
        return true;
    }

    void release() {
        grab = -1;
    }

    boolean click(double x, double y, int button, Runnable refit, Consumer<RecipeTreeNode> focus,
                  Consumer<ItemStack> chooseRecipe) {
        if (!contains(x, y)) return false;
        if (button == 0 && y < 22 && x >= right - 18) {
            toggle(refit);
        } else if (button == 0 && y < 22) {
            settings = !settings;
            scroll = 0;
            layout();
        } else if (button == 1) {
            selected = null;
        } else if (button == 0 && selected != null && !settings && y >= bottom - 19) {
            var nodes = stats.matches.get(selected);
            if (x >= right - 20) selected = null;
            else {
                cursor = Math.floorMod(cursor + (x < (left + right) / 2 - 9 ? -1 : 1), nodes.size());
                focus.accept(nodes.get(cursor));
            }
        } else if (button == 0 && overflow() > 0 && x >= right - 6 && y >= TOP && y < TOP + capacity * STEP) {
            int dy = (int) y - thumbY();
            grab = dy >= 0 && dy < thumbHeight() ? dy : thumbHeight() / 2;
            drag(y);
        } else if (button == 0) {
            Slot slot = slotAt(x, y);
            if (slot != null && settings) {
                if (!enabled.remove(slot.section())) enabled.add(slot.section());
                if (!enabled.contains(Section.CATEGORIES)) selected = null;
            } else if (slot != null && slot.entry() != null) {
                if (slot.section() == Section.CATEGORIES) {
                    selected = slot.key();
                    cursor = 0;
                    focus.accept(stats.matches.get(selected).get(0));
                } else {
                    chooseRecipe.accept(slot.entry().stack());
                }
            }
        }
        return true;
    }

    int outline(RecipeTreeNode node) {
        if (!open || selected == null || node.recipe() == null || node.crafts().isZero()) return 0;
        if (node == stats.matches.get(selected).get(cursor)) return 0xFFFFD35C;
        return selected.equals(node.recipe().ref().category().getRecipeType().getUid().toString()) ? BLUE : 0;
    }

    private static Component label(String key, Object... args) {
        return Component.translatable("advancedjei.recipe_tree.stats." + key, args);
    }

    private static Component title(Section section) {
        return label(section.name().toLowerCase(Locale.ROOT));
    }


    private int columns() {
        return Math.max(1, (right - left - 10) / STEP);
    }

    private int gridX() {
        return left + (right - left - 6 - columns() * STEP + 2) / 2;
    }

    private void layout() {
        rows.clear();
        int columns = columns();
        for (Section section : Section.values()) {
            var entries = stats.sections.get(section);
            if (!settings && (!enabled.contains(section) || entries.isEmpty())) continue;
            rows.add(List.of(new Slot(section, null, null)));
            if (settings) continue;
            List<Slot> row = new ArrayList<>(columns);
            for (var entry : entries.entrySet()) {
                if (row.size() == columns) row = new ArrayList<>(columns);
                if (row.isEmpty()) rows.add(row);
                row.add(new Slot(section, entry.getKey(), entry.getValue()));
            }
        }
        scroll = Math.min(scroll, overflow());
    }

    private Slot slotAt(double x, double y) {
        if (x < left || x >= right - 6 || y < TOP || y >= TOP + capacity * STEP) return null;
        int index = scroll + (int) (y - TOP) / STEP;
        if (index >= rows.size()) return null;
        var row = rows.get(index);
        if (row.get(0).entry() == null) return row.get(0);
        int dx = (int) x - gridX();
        int dy = ((int) y - TOP) % STEP;
        if (dx < 0 || dx % STEP >= 18 || dy < 1 || dy > 18 || dx / STEP >= row.size()) return null;
        return row.get(dx / STEP);
    }

    void render(GuiGraphics g, Font font, int mx, int my) {
        if (!open) return;
        boolean hover = contains(mx, my);
        g.fill(left, 4, right, bottom, 0xFF101722);
        g.fill(left, 4, right, 22, hover && my < 22 ? 0xFF35536D : 0xFF23374B);
        String heading = label(settings ? "back" : "sections").getString();
        g.drawString(font, font.plainSubstrByWidth(heading, right - left - 64), left + 5, 9, WHITE);
        g.fill(right - 56, 6, right - 18, 20, overMode(mx, my) ? 0xFF486884 : 0xFF142434);
        g.drawCenteredString(font, label(inventory ? "craft" : "view"), right - 37, 9,
            inventory ? 0xFF63FFA1 : BLUE);
        g.drawString(font, "\u00D7", right - 12, 9, WHITE);
        Component summary = label("summary", stats.recipes.size(), TreeAmounts.compact(stats.total));
        g.drawString(font, font.plainSubstrByWidth(summary.getString(), right - left - 8), left + 4, 28, BLUE);
        Slot hovered = slotAt(mx, my);
        for (int i = scroll; i < Math.min(rows.size(), scroll + capacity); i++) {
            var row = rows.get(i);
            var first = row.get(0);
            int y = TOP + (i - scroll) * STEP;
            if (first.entry() == null) {
                g.fill(left + 1, y + 1, right - 6, y + STEP - 1, first == hovered ? 0xFF30465C : 0xFF1D2B3B);
                String prefix = !settings ? "" : enabled.contains(first.section()) ? "[x] " : "[ ] ";
                String text = prefix + title(first.section()).getString();
                g.drawString(font, font.plainSubstrByWidth(text, right - left - 11), left + 5, y + 6, BLUE);
            } else {
                for (int col = 0; col < row.size(); col++) {
                    var slot = row.get(col);
                    drawSlot(g, font, slot, gridX() + col * STEP, y + 1, slot == hovered);
                }
            }
        }
        if (overflow() > 0) {
            g.fill(right - 5, TOP, right - 1, TOP + capacity * STEP, 0xFF263444);
            g.fill(right - 5, thumbY(), right - 1, thumbY() + thumbHeight(), grab >= 0 ? WHITE : BLUE);
        }
        if (selected != null && !settings) {
            g.fill(left, bottom - 19, right, bottom, 0xFF23374B);
            g.drawString(font, "<", left + 7, bottom - 14, WHITE);
            g.drawCenteredString(font, (cursor + 1) + " / " + stats.matches.get(selected).size(),
                (left + right) / 2 - 9, bottom - 14, WHITE);
            g.drawString(font, ">", right - 33, bottom - 14, WHITE);
            g.drawString(font, "\u00D7", right - 12, bottom - 14, WHITE);
        } else if (!inventory && !settings) {
            g.drawString(font, label("mode"), left + 4, bottom - 14, 0xFFA8B4C4);
        }
        if (hovered != null && hovered.entry() != null) tooltip(g, font, hovered, mx, my);
        else if (hovered != null && hovered.section() == Section.READY) g.renderTooltip(font, label("ready_hint"), mx, my);
        else if (hover && my >= 22 && my < TOP) g.renderTooltip(font, summary, mx, my);
    }

    private void drawSlot(GuiGraphics g, Font font, Slot slot, int x, int y, boolean hover) {
        Entry entry = slot.entry();
        boolean machine = slot.section() == Section.CATEGORIES;
        boolean active = machine && slot.key().equals(selected);
        int background = switch (slot.section()) {
            case MISSING -> 0xFF884746;
            case STOCK, READY -> 0xFF426B50;
            case PENDING -> 0xFF826439;
            case LEFTOVERS -> 0xFF48494E;
            default -> 0xFF596675;
        };
        g.fill(x, y, x + 18, y + 18, 0xFF9BA7B3);
        g.fill(x, y, x + 17, y + 17, 0xFF080D14);
        g.fill(x + 1, y + 1, x + 17, y + 17, background);
        if (active || hover) g.renderOutline(x, y, 18, 18, active ? 0xFFFFD35C : WHITE);
        var amount = entry.amount();
        String text = amount.fitsLong() ? RecipeTreeFormat.formatNumber(amount.longValue()) : TreeAmounts.compact(amount);
        if (machine) {
            drawMachine(g, entry, x + 1, y + 1, 16, 0);
            number(g, font, "\u00D7" + text, x, y, true, true, WHITE);
            number(g, font, Integer.toString(stats.recipeCounts.get(slot.key())), x, y, false, false, WHITE);
        } else {
            var stack = entry.stack();
            if (!FluidRecipeIntegration.render(g, stack, x + 1, y + 1)) g.renderItem(stack, x + 1, y + 1);
            if (entry.category() != null) drawMachine(g, entry, x, y, 9, 200);
            boolean fluid = entry.category() == null && FluidRecipeIntegration.treeFluid(stack).isPresent();
            number(g, font, fluid ? FluidRecipeIntegration.formatAmount(amount) : text, x, y, fluid, false,
                chances(slot).isEmpty() ? WHITE : OutputChances.ORANGE);
        }
    }

    private void drawMachine(GuiGraphics g, Entry entry, int x, int y, int size, int z) {
        var icon = RecipeTreeFavorites.categoryIcon(entry.category());
        g.pose().pushPose();
        g.pose().translate(x, y, z);
        if (icon == null) {
            g.pose().scale(size / 16f, size / 16f, 1);
            RecipeTreeIcons.drawCategoryFallback(g, 1, 1, WHITE);
        } else {
            float scale = (float) size / Math.max(1, Math.max(icon.getWidth(), icon.getHeight()));
            g.pose().scale(scale, scale, 1);
            icon.draw(g, 0, 0);
        }
        g.pose().popPose();
    }

    private void number(GuiGraphics g, Font font, String text, int x, int y, boolean left, boolean upper, int color) {
        int length = Math.max(1, font.width(text));
        float scale = Math.min(0.8f, 16f / length);
        g.pose().pushPose();
        g.pose().translate(x + (left ? 1 : 17 - length * scale), y + (upper ? 1 : 17 - 8 * scale), 380);
        g.pose().scale(scale, scale, 1);
        g.drawString(font, text, 0, 0, color);
        g.pose().popPose();
    }

    private void tooltip(GuiGraphics g, Font font, Slot slot, int mx, int my) {
        Entry entry = slot.entry();
        List<Component> tip = new ArrayList<>();
        if (slot.section() == Section.CATEGORIES) {
            tip.add(entry.category().getTitle());
            tip.add(label("counts", TreeAmounts.full(entry.amount()), stats.recipeCounts.get(slot.key())));
            tip.add(label("locate"));
        } else {
            var fluid = FluidRecipeIntegration.treeFluid(entry.stack());
            tip.add(fluid.isPresent() ? fluid.get().getDisplayName() : entry.stack().getHoverName());
            if (entry.category() != null) tip.add(entry.category().getTitle());
            String unit = entry.category() == null && fluid.isPresent() ? " mB" : "";
            tip.add(title(slot.section()).copy().append("  " + TreeAmounts.full(entry.amount()) + unit));
            var hints = chances(slot);
            if (!hints.isEmpty()) {
                tip.addAll(hints);
                tip.add(label("chance_hint").copy().withStyle(ChatFormatting.GRAY));
            }
            if (inventory && (slot.section() == Section.INPUTS || slot.section() == Section.MISSING
                || slot.section() == Section.STOCK)) {
                Entry required = stats.sections.get(Section.INPUTS).get(slot.key());
                Entry supplied = stats.sections.get(Section.STOCK).get(slot.key());
                if (required != null) {
                    var stock = supplied == null ? PlannerAmount.ZERO : supplied.amount();
                    tip.add(label("stock_ratio", TreeAmounts.full(stock), TreeAmounts.full(required.amount()) + unit)
                        .copy().withStyle(stock.compareTo(required.amount()) >= 0
                            ? ChatFormatting.GREEN : ChatFormatting.RED));
                }
            }
            if (slot.section() == Section.MISSING) {
                if (inspected != entry) {
                    inspected = entry;
                    blocked = new CandidateSupply.BlockedExample();
                }
                blocked.advance(entry.stack()).ifPresent(item -> tip.add(label("blocked_example", item.getHoverName())
                    .copy().withStyle(ChatFormatting.GRAY)));
            }
            tip.add(label("view_recipes"));
            if (slot.section() == Section.READY) tip.add(label("ready_hint"));
        }
        g.renderTooltip(font, tip, Optional.empty(), mx, my);
    }
}
