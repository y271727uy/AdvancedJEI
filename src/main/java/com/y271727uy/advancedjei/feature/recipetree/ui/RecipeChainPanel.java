package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.advancedjei.input.AdvancedKeys;

import com.y271727uy.advancedjei.feature.recipetree.core.model.Analysis;
import com.y271727uy.advancedjei.feature.recipetree.core.model.CraftStep;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;

import com.y271727uy.advancedjei.feature.bookmark.BookmarkGroup;
import com.y271727uy.advancedjei.feature.bookmark.BookmarkPage;
import com.y271727uy.advancedjei.feature.bookmark.NativeDrag;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;


import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.common.input.interaction.InputAction;
import mezz.jei.common.util.ImmutableRect2i;
import mezz.jei.gui.overlay.ingredients.IngredientGridWithNavigation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.tooltip.TooltipRenderUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Gutter hit targets are projections of the slots on the current JEI page only. */
public final class RecipeChainPanel {
    public static final int WIDTH = 7;
    private record Bar(BookmarkGroup group, ImmutableRect2i area) {}
    private final List<Bar> bars = new ArrayList<>();
    private BookmarkPage cachedPage;
    private BookmarkGroup hovered;
    private BookmarkGroup pendingDelete;
    private boolean globalDelete;
    private long deadline;
    private int scroll;
    private int maxScroll;
    private RecipeTree cachedSectionTree;
    private boolean cachedSectionShift;
    private Analysis cachedSectionAnalysis;
    private List<CraftStep> cachedSectionSteps;
    private List<Section> cachedSections = List.of();

    public final NativeDrag nativeDrag = new NativeDrag(WIDTH);

    public void draw(GuiGraphics g, IngredientGridWithNavigation grid, boolean shown, int mx, int my) {
        var page = nativeDrag.frame(grid, shown, mx, my);
        page.drawNative(g, mx, my);
        if (page != cachedPage) {
            cachedPage = page;
            bars.clear();
            for (var bar : page.bars()) {
                if (bar.crafting() != null && !bar.area().isEmpty()) bars.add(new Bar(bar.crafting(), bar.area()));
            }
        }
        int left = page.left();
        var current = groupAt(mx, my);
        if (hovered != current) {
            hovered = current;
            scroll = maxScroll = 0;
        }
        if (pendingDelete != null && !confirming(pendingDelete, globalDelete)) pendingDelete = null;
        if (bars.isEmpty()) return;
        var selected = RecipeTreeSession.selectedGroup();
        for (var bar : bars) {
            var area = bar.area();
            var group = bar.group();
            int top = area.getY(), bottom = top + area.getHeight();
            int inset = Math.min(4, area.getHeight() / 4);
            if (group == hovered) g.fill(area.getX(), top, left, bottom, 0x33FFFFFF);
            int color = group == selected ? 0xFFEEEEEE : 0xFFCCCCCC;
            if (!group.linked) color &= 0x88FFFFFF;
            if (confirming(group, false)) color = 0xFFFF5555;
            int edge = Math.max(area.getX(), left - 4);
            g.fill(edge, top + inset, left - 1, top + inset + 1, color);
            g.fill(edge, top + inset, edge + (group == selected ? 2 : 1), bottom - inset, color);
            g.fill(edge, bottom - inset - 1, left - 1, bottom - inset, color);
        }
    }

    public BookmarkGroup groupAt(double x, double y) {
        for (var bar : bars) {
            if (bar.area().contains(x, y) && RecipeTreeFavorites.isActive()
                && RecipeTreeSession.groups().contains(bar.group())) return bar.group();
        }
        return null;
    }

    public boolean contains(double x, double y) {
        return nativeDrag.contains(x, y) || groupAt(x, y) != null;
    }

    public boolean confirming(BookmarkGroup group, boolean global) {
        return group != null && group == pendingDelete && global == globalDelete && System.nanoTime() - deadline < 0;
    }

    public void requestDelete(BookmarkGroup group, boolean global) {
        if (confirming(group, global)) {
            pendingDelete = null;
            RecipeTreeSession.removeGroup(group);
            return;
        }
        pendingDelete = group;
        globalDelete = global;
        deadline = System.nanoTime() + 3_000_000_000L;
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(label(global ? "clear_confirm" : "group_confirm"), true);
    }

    public InputAction action(BookmarkGroup group, mezz.jei.common.input.UserInput input) {
        var key = input.getKey();
        boolean delete = AdvancedKeys.GROUP_DELETE.pressed(key);
        boolean fold = AdvancedKeys.GROUP_FOLD.pressed(key);
        boolean open = AdvancedKeys.GROUP_TREE.pressed(key);
        boolean select = Screen.hasShiftDown() && !Screen.hasControlDown() && !Screen.hasAltDown();
        if (!delete && !fold && !open) {
            if (!input.isMouseInput() || key.getValue() > 1 || Screen.hasControlDown() || Screen.hasAltDown()) return null;
        }
        return new InputAction(release -> {
            if (release.isSimulate()) return;
            if (delete) {
                requestDelete(group, false);
                return;
            }
            pendingDelete = null;
            scroll = 0;
            if (fold) group.collapsed = !group.collapsed;
            else if (open) {
                RecipeTreeSession.openGroup(group);
                RecipeTreeScreen.openCurrent(Minecraft.getInstance().screen);
                return;
            } else if (key.getValue() == 1) group.linked = !group.linked;
            else if (select) {
                RecipeTreeSession.selectGroup(group);
                return;
            } else group.rows = !group.rows;
            RecipeTreeSession.groupChanged(group);
        });
    }

    public boolean scroll(double x, double y, double delta) {
        if (nativeDrag.dragging()) return true;
        var group = groupAt(x, y);
        if (group == null || delta == 0) return false;
        pendingDelete = null;
        int direction = delta > 0 ? 1 : -1;
        if (Screen.hasControlDown() && group.linked) {
            var tree = group.tree;
            tree.setBatches(tree.batches().add(direction * (Screen.hasAltDown() ? 10 : 1)));
            RecipeTreeSession.groupChanged(group);
        } else if (Screen.hasAltDown() && !Screen.hasControlDown()) {
            RecipeTreeSession.moveGroup(group, -direction);
        } else {
            scroll = Math.max(0, Math.min(maxScroll, scroll - direction * 18));
        }
        return true;
    }

    private record Entry(ItemStack stack, PlannerAmount count, IDrawable badge, String amountText) {}
    private record Section(String key, int color, List<Entry> items, boolean names) {}

    private static Entry entry(ItemStack stack, PlannerAmount count, IDrawable badge, boolean rawFluidMillibuckets) {
        String amountText = FluidRecipeIntegration.fluidKey(stack).isPresent()
            ? FluidRecipeIntegration.formatAmount(rawFluidMillibuckets
                ? count : FluidRecipeIntegration.amountForUnits(stack, count))
            : RecipeTreeFavorites.amount(count);
        return new Entry(stack, count, badge, amountText);
    }

    private List<Section> sections(RecipeTree tree, boolean shift) {
        var analysis = RecipeTreeSession.analysis(tree);
        if (analysis == null) return List.of();
        var steps = shift ? tree.craftingSteps() : List.<CraftStep>of();
        if (cachedSectionTree == tree
            && cachedSectionShift == shift
            && cachedSectionAnalysis == analysis
            && cachedSectionSteps == steps) {
            return cachedSections;
        }
        List<Entry> outputs = new ArrayList<>(), needed = new ArrayList<>(),
            missing = new ArrayList<>(), materials = new ArrayList<>();
        outputs.add(entry(tree.root().stack(), tree.root().amount(), null, false));
        if (shift) {
            for (var cost : analysis.leftovers()) outputs.add(entry(cost.stack(), cost.required(), null, false));
            for (var step : steps) {
                if (step.remaining().signum() > 0) needed.add(entry(step.stack(), step.remaining(),
                    RecipeTreeFavorites.categoryIcon(step.recipe().category()), false));
            }
        }
        for (var cost : analysis.costs()) {
            if (!shift) materials.add(entry(cost.stack(), cost.required(), null, false));
            else {
                if (cost.missing().signum() > 0) missing.add(entry(cost.stack(), cost.missing(), null, false));
                PlannerAmount required = cost.required();
                boolean fluid = FluidRecipeIntegration.fluidKey(cost.stack()).isPresent();
                if (fluid) required = FluidRecipeIntegration.amountForUnits(cost.stack(), required);
                PlannerAmount available = required.min(PlannerAmount.of(cost.supplied()));
                if (available.signum() > 0) materials.add(entry(cost.stack(), available, null, true));
            }
        }
        var descending = Comparator.comparing(Entry::count).reversed();
        missing.sort(descending);
        materials.sort(descending);
        List<Section> built = List.of(
            new Section("output", 0xFFEEEEEE, outputs, outputs.size() == 1),
            new Section("needed", 0xFFCCCCCC, needed, false),
            new Section("missing", 0xFFFFFFFF, missing, true),
            new Section(shift ? "available" : "input", 0xFFCCCCCC, materials, shift)
        );
        cachedSectionTree = tree;
        cachedSectionShift = shift;
        cachedSectionAnalysis = analysis;
        cachedSectionSteps = steps;
        cachedSections = built;
        return built;
    }

    private static Component label(String key) {
        var binding = switch (key) {
            case "group_delete", "group_confirm" -> AdvancedKeys.GROUP_DELETE;
            case "disabled" -> AdvancedKeys.GROUP_TREE;
            case "controls" -> AdvancedKeys.GROUP_FOLD;
            default -> null;
        };
        String id = "advancedjei.chain." + key;
        return binding == null ? Component.translatable(id) : Component.translatable(id, binding.getTranslatedKeyMessage());
    }

    public void tooltip(GuiGraphics g, int mx, int my) {
        if (nativeDrag.tooltip(g, mx, my)) return;
        var group = groupAt(mx, my);
        if (group == null) return;
        var tree = group.tree;
        var mc = Minecraft.getInstance();
        Font font = mc.font;
        boolean shift = Screen.hasShiftDown();
        var sections = group.linked ? sections(tree, shift) : List.<Section>of();
        int sw = g.guiWidth(), sh = g.guiHeight();
        int width = Math.min(sw - 16, Math.max(162, Math.min(252, font.width(label("controls")))));
        int columns = Math.max(1, width / 18);
        int height = 59;
        for (var section : sections) {
            if (section.items.isEmpty()) continue;
            int perRow = section.names ? 1 : columns;
            height += 14 + 18 * ((section.items.size() + perRow - 1) / perRow);
        }
        int visible = Math.min(height, sh - 16);
        maxScroll = height - visible;
        scroll = Math.min(scroll, maxScroll);
        int x = Math.min(mx + 12, sw - width - 8);
        int top = Math.max(8, Math.min(my - 12, sh - visible - 8));
        g.pose().pushPose();
        g.pose().translate(0, 0, 400);
        TooltipRenderUtil.renderTooltipBackground(g, x, top, width, visible, 0);
        g.enableScissor(x - 1, top, x + width + 2, top + visible);
        int y = top - scroll;
        var header = Component.translatable(tree.manual() ? "advancedjei.chain.manual_header" : "advancedjei.chain.auto_header",
            RecipeTreeSession.groups().indexOf(group) + 1, tree.root().stack().getHoverName(), TreeAmounts.full(tree.batches()));
        g.drawString(font, font.plainSubstrByWidth(header.getString(), width), x, y,
            group == RecipeTreeSession.selectedGroup() ? 0xFFEEEEEE : 0xFFCCCCCC);
        y += 13;
        for (var section : sections) {
            if (section.items.isEmpty()) continue;
            g.drawString(font, label(section.key), x, y, section.color);
            y += 11;
            int perRow = section.names ? 1 : columns;
            for (int i = 0; i < section.items.size(); i++) {
                int sy = y + i / perRow * 18;
                if (sy + 17 < top || sy >= top + visible) continue;
                var entry = section.items.get(i);
                int sx = x + i % perRow * 18;
                if (!FluidRecipeIntegration.render(g, entry.stack, sx, sy)) g.renderItem(entry.stack, sx, sy);
                String amount = entry.amountText;
                if (section.names) {
                    String name = font.plainSubstrByWidth(entry.stack.getHoverName().getString(),
                        Math.max(0, width - 26 - font.width(amount)));
                    g.drawString(font, name, sx + 20, sy + 4, 0xFFFFFFFF);
                    g.drawString(font, amount, x + width - font.width(amount), sy + 4, section.color);
                } else RecipeTreeFavorites.AmountOverlay.draw(g, amount, 0xFFFFFFFF, entry.badge, sx, sy);
            }
            y += 3 + 18 * ((section.items.size() + perRow - 1) / perRow);
        }
        g.fill(x, y, x + width, y + 1, 0xFF555555);
        drawHint(g, font, x, y + 3, width, label("controls"));
        drawHint(g, font, x, y + 14, width, label(group.linked ? "details" : "disabled"));
        drawHint(g, font, x, y + 25, width, label("group_select_move"));
        drawHint(g, font, x, y + 36, width, label(confirming(group, false) ? "group_confirm" : "group_delete"));
        g.disableScissor();
        if (maxScroll > 0) {
            int thumb = Math.max(4, visible * visible / height);
            int pos = top + scroll * (visible - thumb) / maxScroll;
            g.fill(x + width + 2, pos, x + width + 3, pos + thumb, 0xFFAAAAAA);
        }
        g.pose().popPose();
    }

    private static void drawHint(GuiGraphics g, Font font, int x, int y, int width, Component text) {
        float scale = Math.min(1, (float) width / Math.max(1, font.width(text)));
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        g.pose().scale(scale, scale, 1);
        g.drawString(font, text, 0, 0, 0xFFAAAAAA);
        g.pose().popPose();
    }
}
