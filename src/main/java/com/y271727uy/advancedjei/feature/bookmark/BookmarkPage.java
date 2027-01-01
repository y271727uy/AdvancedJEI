package com.y271727uy.advancedjei.feature.bookmark;

import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import mezz.jei.common.util.ImmutableRect2i;
import mezz.jei.gui.overlay.ingredients.IngredientListSlot;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayList;
import java.util.List;

/** A projection of actual, unblocked JEI cells. Padding never becomes a draggable entry. */
public final class BookmarkPage {
    public record Cell(IngredientListSlot slot, String key, String group, BookmarkGroup crafting) {
        public ImmutableRect2i area() { return slot.getArea(); }
    }

    public record Row(ImmutableRect2i gutter, List<Cell> cells) {
        public String group() { return cells.get(0).group(); }
        public BookmarkGroup crafting() { return cells.get(0).crafting(); }
        public String first() { return cells.get(0).key(); }
        public String last() { return cells.get(cells.size() - 1).key(); }
        public boolean contains(double x, double y) {
            if (gutter.contains(x, y)) return true;
            for (Cell cell : cells) if (cell.area().contains(x, y)) return true;
            return false;
        }
    }

    public record Bar(ImmutableRect2i area, String group, BookmarkGroup crafting) {}

    private final List<Row> rows = new ArrayList<>();
    private final List<Bar> bars = new ArrayList<>();
    private int left = Integer.MAX_VALUE;
    private int right;

    public BookmarkPage(List<IngredientListSlot> slots, int width) {
        // A blocked cell can push a group's tail onto the next group's first row.
        // Split the gutter between all owners of that row, retaining their true item hit boxes.
        for (var slot : slots) {
            var rect = slot.getArea();
            left = Math.min(left, rect.getX());
            right = Math.max(right, rect.getX() + rect.getWidth());
        }
        List<Cell> line = new ArrayList<>();
        int y = -1;
        for (var slot : slots) {
            if (slot.isBlocked() || slot.getElement() == null) continue;
            BookmarkGroup crafting = RecipeTreeFavorites.groupOf(slot.getElement());
            String key = crafting == null ? NativeBookmarks.key(slot.getElement()) : "";
            if (key.isEmpty() && crafting == null) continue;
            if (y != slot.getArea().getY()) {
                addLine(line, width);
                line.clear();
                y = slot.getArea().getY();
            }
            line.add(new Cell(slot, key, key.isEmpty() ? "" : NativeBookmarks.groupOf(key), crafting));
        }
        addLine(line, width);
    }

    private void addLine(List<Cell> line, int width) {
        if (line.isEmpty()) return;
        var rect = line.get(0).area();
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int i = 1; i < line.size(); i++) {
            Cell a = line.get(i - 1), b = line.get(i);
            if (a.crafting != b.crafting || !a.group.equals(b.group)) starts.add(i);
        }
        int segments = starts.size();
        starts.add(line.size());
        int x = Math.max(0, left - width);
        for (int i = 0; i < segments; i++) {
            int top = rect.getY() + i * rect.getHeight() / segments;
            int bottom = rect.getY() + (i + 1) * rect.getHeight() / segments;
            var area = new ImmutableRect2i(x, top, left - x, bottom - top);
            Row row = new Row(area, List.copyOf(line.subList(starts.get(i), starts.get(i + 1))));
            rows.add(row);
            if (row.crafting() == null && row.group().isEmpty()) continue;
            if (!bars.isEmpty()) {
                Bar previous = bars.get(bars.size() - 1);
                if (previous.crafting() == row.crafting() && previous.group().equals(row.group())) {
                    bars.remove(bars.size() - 1);
                    top = previous.area().getY();
                    area = new ImmutableRect2i(x, top, left - x, bottom - top);
                }
            }
            bars.add(new Bar(area, row.group(), row.crafting()));
        }
    }

    public List<Bar> bars() { return bars; }
    public List<Row> rows() { return rows; }
    public int left() { return left; }
    public int right() { return right; }

    public Row rowAt(double x, double y) {
        for (var row : rows) if (row.contains(x, y)) return row;
        return null;
    }

    public Cell cellAt(double x, double y) {
        for (var row : rows) for (var cell : row.cells) if (cell.area().contains(x, y)) return cell;
        return null;
    }

    public Bar barFor(Row row) {
        for (Bar bar : bars) if (bar.crafting == row.crafting() && bar.group.equals(row.group())) return bar;
        return null;
    }

    public void drawNative(GuiGraphics graphics, int x, int y) {
        for (var row : rows) {
            if (row.crafting() != null) continue;
            var area = row.gutter();
            int top = area.getY(), bottom = top + area.getHeight();
            if (area.contains(x, y)) graphics.fill(area.getX(), top, left, bottom, 0x40FFFFFF);
            if (row.group().isEmpty()) {
                graphics.fill(left - 4, top + 3, left - 3, bottom - 3, 0x60AAAAAA);
                continue;
            }
            String target = NativeBookmarks.target(row.group());
            for (var cell : row.cells()) {
                if (!cell.key().equals(target)) continue;
                int px = cell.area().getX(), py = cell.area().getY();
                graphics.fill(px, py, px + 6, py + 2, 0xFFEEEEEE);
                graphics.fill(px, py + 2, px + 2, py + 6, 0xFFEEEEEE);
            }
        }
        for (Bar bar : bars) {
            if (bar.crafting != null || bar.area.isEmpty()) continue;
            int color = NativeBookmarks.linked(bar.group) ? 0xFFCCCCCC : 0xFF888888;
            int top = bar.area.getY() + 1, bottom = top + bar.area.getHeight() - 2;
            int edge = Math.max(bar.area.getX(), left - 5);
            graphics.fill(edge, top, left - 1, top + 1, color);
            graphics.fill(edge, top, edge + 1, bottom, color);
            graphics.fill(edge, bottom - 1, left - 1, bottom, color);
            if (NativeBookmarks.collapsed(bar.group)) graphics.fill(edge, (top + bottom) / 2, left - 1, (top + bottom) / 2 + 1, color);
        }
    }
}
