package com.y271727uy.advancedjei.feature.bookmark;

import com.mojang.blaze3d.platform.InputConstants;
import com.y271727uy.advancedjei.feature.bookmark.BookmarkPage.Cell;
import com.y271727uy.advancedjei.feature.bookmark.BookmarkPage.Row;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import mezz.jei.common.Internal;
import mezz.jei.common.input.UserInput;
import mezz.jei.common.input.interaction.IInputInteraction;
import mezz.jei.common.input.interaction.InputAction;
import mezz.jei.common.util.ImmutableRect2i;
import mezz.jei.common.util.SafeIngredientUtil;
import mezz.jei.gui.bookmarks.IBookmark;
import mezz.jei.gui.bookmarks.RecipeBookmark;
import mezz.jei.gui.input.DragSource;
import mezz.jei.gui.overlay.elements.IElement;
import mezz.jei.gui.overlay.ingredients.IngredientGridWithNavigation;
import mezz.jei.gui.overlay.ingredients.IngredientListSlot;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/** One capture per overlay. The current page provides geometry, the press snapshot provides order. */
public final class NativeDrag {
    private enum Kind { CREATE, EXTEND, REMOVE, SORT, ITEM }
    private final int width;
    private BookmarkPage page;
    private IngredientGridWithNavigation grid;
    private Capture active;
    private boolean cachedShown;
    private IngredientGridWithNavigation cachedGrid;
    private long cachedNativeRevision = Long.MIN_VALUE;
    private List<IElement<?>> cachedSynthetic;
    private long cachedSlotFingerprint;

    public NativeDrag(int width) {
        this.width = width;
        page = new BookmarkPage(List.of(), width);
    }

    public BookmarkPage frame(IngredientGridWithNavigation contents, boolean shown, int x, int y) {
        grid = contents;
        if (!shown || (active != null && !active.valid())) cancel();
        if (active != null && active.dragging) active.flip(x, y);
        List<IngredientListSlot> slots = shown ? contents.getAllSlots() : List.of();
        long nativeRevision = NativeBookmarks.revision();
        List<IElement<?>> synthetic = RecipeTreeFavorites.elements();
        long fingerprint = slotFingerprint(slots);
        if (cachedShown != shown
            || cachedGrid != contents
            || cachedNativeRevision != nativeRevision
            || cachedSynthetic != synthetic
            || cachedSlotFingerprint != fingerprint) {
            page = new BookmarkPage(slots, width);
            cachedShown = shown;
            cachedGrid = contents;
            cachedNativeRevision = nativeRevision;
            cachedSynthetic = synthetic;
            cachedSlotFingerprint = fingerprint;
        }
        return page;
    }

    private static long slotFingerprint(List<IngredientListSlot> slots) {
        long hash = slots.size();
        for (int i = 0, n = slots.size(); i < n; i++) {
            IngredientListSlot slot = slots.get(i);
            ImmutableRect2i area = slot.getArea();
            hash = hash * 31L + (slot.isBlocked() ? 1L : 0L);
            hash = hash * 31L + System.identityHashCode(slot.getElement());
            hash = hash * 31L + area.getX();
            hash = hash * 31L + area.getY();
            hash = hash * 31L + area.getWidth();
            hash = hash * 31L + area.getHeight();
        }
        return hash;
    }

    public boolean contains(double x, double y) {
        var row = page.rowAt(x, y);
        return row != null && row.crafting() == null && row.gutter().contains(x, y);
    }

    public boolean dragging() { return active != null && active.dragging; }

    public void cancel() {
        if (active != null) active.cancel();
    }

    /** JEI tries every drag source until one accepts. Only take priority for Shift + native item. */
    public List<DragSource> sources(List<DragSource> originals, BooleanSupplier visible) {
        var sources = new ArrayList<DragSource>();
        sources.add(new DragSource(visible, (screen, input) -> beginItem(input)));
        // A gutter gesture has already been claimed by the controls pass.
        for (DragSource source : originals) {
            sources.add(new DragSource(() -> active == null && source.enabled().getAsBoolean(), source.start()));
        }
        return sources;
    }

    /** Also used by controls when Forge's configured left-click mapping excludes Shift. */
    public Optional<IInputInteraction> beginItem(UserInput input) {
        if (active != null || !shiftOnly() || input.getKey().getValue() != 0 || !canDrag()) return Optional.empty();
        var cell = page.cellAt(input.getMouseX(), input.getMouseY());
        if (cell == null || cell.key().isEmpty()) return Optional.empty();
        var element = cell.slot().getElement();
        if (element == null || !element.isVisible() || element.getBookmark().isEmpty()
                || !cell.key().equals(NativeBookmarks.key(element))) return Optional.empty();
        return Optional.of(start(input, Kind.ITEM, page.rowAt(input.getMouseX(), input.getMouseY()),
            element.getBookmark().get(), cell.key(), null));
    }

    private static boolean shiftOnly() {
        return Screen.hasShiftDown() && !Screen.hasControlDown() && !Screen.hasAltDown();
    }

    private static boolean canDrag() {
        var player = Minecraft.getInstance().player;
        return player != null && player.containerMenu.getCarried().isEmpty();
    }

    public Optional<IInputInteraction> begin(UserInput input, InputAction craftingClick) {
        double x = input.getMouseX(), y = input.getMouseY();
        Row row = page.rowAt(x, y);
        if (row == null || active != null) return Optional.empty();
        boolean left = input.getKey().getValue() == 0;
        // Item-slot clicks belong to JEI, including Alt+right-click to give one item.
        if (!row.gutter().contains(x, y)) return Optional.empty();
        if (row.crafting() != null) {
            if (!left || !shiftOnly() || !canDrag()) return Optional.empty();
            return Optional.of(start(input, Kind.SORT, row, null, "", craftingClick));
        }
        String group = row.group();
        if (!group.isEmpty() && input.getKey().getValue() == 1 && Screen.hasAltDown()
                && !Screen.hasShiftDown() && !Screen.hasControlDown()) {
            long revision = NativeBookmarks.revision();
            return Optional.of(InputAction.run(() -> NativeBookmarks.cycleTarget(group))
                .when(() -> revision == NativeBookmarks.revision())
                .within((rx, ry) -> {
                    Row hit = page.rowAt(rx, ry);
                    return hit != null && hit.gutter().contains(rx, ry) && group.equals(hit.group());
                }));
        }
        boolean dissolve = !left && Screen.hasControlDown() && Screen.hasShiftDown() && !Screen.hasAltDown();
        InputAction click = InputAction.run(() -> {
            if (group.isEmpty()) return;
            if (dissolve) NativeBookmarks.dissolve(group);
            else if (left) NativeBookmarks.toggleFold(group);
            else NativeBookmarks.toggleChain(group);
        }).within((rx, ry) -> {
            Row hit = page.rowAt(rx, ry);
            return hit != null && hit.gutter().contains(rx, ry) && group.equals(hit.group()) && hit.crafting() == null;
        });
        if (dissolve || !canDrag() || (!left && group.isEmpty())) return Optional.of(click);
        Kind kind = group.isEmpty() ? Kind.CREATE : !left ? Kind.REMOVE : shiftOnly() ? Kind.SORT : Kind.EXTEND;
        return Optional.of(start(input, kind, row, null, "", click));
    }

    private Capture start(UserInput input, Kind kind, Row row, IBookmark bookmark, String key, InputAction click) {
        active = new Capture(input, kind, row, bookmark, key, click);
        return active;
    }

    private static Component hint(String key) { return Component.translatable("advancedjei.native." + key); }

    public boolean tooltip(GuiGraphics graphics, int x, int y) {
        if (dragging()) return true;
        if (!contains(x, y)) return false;
        var row = page.rowAt(x, y);
        var lines = new ArrayList<Component>();
        if (row.group().isEmpty()) lines.add(hint("create"));
        else {
            lines.add(hint(NativeBookmarks.linked(row.group()) ? "linked" : "unlinked"));
            lines.add(hint("controls"));
            lines.add(hint("extend"));
            lines.add(hint("sort"));
            lines.add(hint("target"));
            NativeBookmarks.targetName(row.group()).ifPresent(name ->
                lines.add(Component.translatable("advancedjei.native.selected", name)));
        }
        lines.add(hint("item"));
        lines.add(hint("paging"));
        graphics.renderTooltip(Minecraft.getInstance().font, lines, Optional.empty(), x, y);
        return true;
    }

    public void preview(GuiGraphics graphics, int x, int y) {
        if (!dragging()) return;
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 350);
        active.drop(graphics, x, y);
        if (active.bookmark != null) drawIcon(graphics, active.bookmark.getElement(), x, y);
        graphics.pose().popPose();
    }

    private static <T> void drawIcon(GuiGraphics g, IElement<T> element, int x, int y) {
        var typed = element.getTypedIngredient();
        var renderer = Internal.getJeiRuntime().getIngredientManager().getIngredientRenderer(typed.getType());
        SafeIngredientUtil.render(g, renderer, typed, x - 8, y - 8,
            mezz.jei.api.ingredients.rendering.IIngredientRenderContext.INGREDIENT);
    }

    private static void tint(GuiGraphics graphics, ImmutableRect2i area, int color) {
        if (graphics != null) graphics.fill(area.getX(), area.getY(), area.getX() + area.getWidth(), area.getY() + area.getHeight(), color);
    }

    private final class Capture implements IInputInteraction {
        final Screen screen = Minecraft.getInstance().screen;
        final long revision = NativeBookmarks.revision();
        final List<String> keys = List.copyOf(NativeBookmarks.visibleKeys());
        final List<BookmarkGroup> groups = RecipeTreeSession.groups();
        final double startX, startY;
        final Row origin;
        final Kind kind;
        final IBookmark bookmark;
        final String key;
        final InputAction click;
        boolean dragging;
        int direction;
        long flipAfter;

        Capture(UserInput input, Kind kind, Row origin, IBookmark bookmark, String key, InputAction click) {
            this.startX = input.getMouseX();
            this.startY = input.getMouseY();
            this.kind = kind;
            this.origin = origin;
            this.bookmark = bookmark;
            this.key = key;
            this.click = click;
        }

        boolean valid() {
            var mc = Minecraft.getInstance();
            return active == this && mc.screen == screen && mc.isWindowActive() && canDrag()
                && revision == NativeBookmarks.revision() && groups.equals(RecipeTreeSession.groups());
        }

        @Override public boolean capturesMouseMovement() { return true; }
        @Override public boolean keepsCaptureOnRepeatedPress() { return true; }

        @Override
        public void drag(double x, double y, InputConstants.Key button, double dx, double dy) {
            if (!valid()) { cancel(); return; }
            if (!dragging && Math.hypot(x - startX, y - startY) > 4) {
                dragging = true;
                // JEI separately completes the selected click before this DragSource. Its click guard
                // checks visibility, just as it does for JEI's built-in BookmarkDrag.
                if (bookmark != null) bookmark.setVisible(false);
            }
        }

        void flip(int x, int y) {
            var pages = grid.getPageDelegate();
            int next = grid.getNextPageButtonArea().contains(x, y) && pages.getPageNumber() + 1 < pages.getPageCount() ? 1
                : grid.getBackButtonArea().contains(x, y) && pages.getPageNumber() > 0 ? -1 : 0;
            long now = Util.getMillis();
            if (next != direction) {
                direction = next;
                flipAfter = now + 450;
                grid.setPageButtonsForcePressed(next > 0, next < 0);
            }
            if (next == 0 || now < flipAfter) return;
            flipAfter = now + 450;
            // A hidden source would shift every subsequent slot during JEI's page rebuild.
            if (bookmark != null) bookmark.setVisible(true);
            try {
                if (next > 0) pages.nextPage(); else pages.previousPage();
            } finally {
                if (bookmark != null && active == this) bookmark.setVisible(false);
            }
        }

        @Override
        public void cancel() {
            if (active != this) return;
            active = null;
            if (bookmark != null && dragging) bookmark.setVisible(true);
            if (direction != 0) grid.setPageButtonsForcePressed(false, false);
        }

        @Override
        public void complete(UserInput release) {
            boolean ok = !release.isSimulate() && valid();
            cancel();
            if (!ok) return;
            if (dragging) drop(null, release.getMouseX(), release.getMouseY());
            else if (click != null) click.complete(release);
        }

        /** A null graphics context commits exactly the operation that was previewed. */
        void drop(GuiGraphics g, double x, double y) {
            Row row = page.rowAt(x, y);
            if (row == null) {
                // Keep a way back to loose bookmarks even after the last loose item was grouped.
                if (kind == Kind.ITEM && !origin.group().isEmpty()) {
                    for (var slot : grid.getAllSlots()) {
                        if (!slot.isBlocked() && slot.getElement() == null && slot.getArea().contains(x, y)) {
                            if (g == null) NativeBookmarks.move(List.of(key), "", "");
                            else tint(g, slot.getArea(), 0x60CCCCCC);
                            break;
                        }
                    }
                }
                return;
            }
            switch (kind) {
                case ITEM -> item(g, row, x, y);
                case SORT -> sort(g, row, y);
                case CREATE, EXTEND, REMOVE -> range(g, row);
            }
        }

        void range(GuiGraphics g, Row row) {
            if (row.crafting() != null) return;
            int a = keys.indexOf(origin.first()), b = keys.indexOf(row.first());
            List<String> selected = NativeBookmarks.range(keys, origin.first(), origin.last(), row.first(), row.last(),
                kind == Kind.REMOVE ? origin.group() : "");
            if (selected.isEmpty()) return;
            if (g != null) {
                for (Row visible : page.rows()) for (Cell cell : visible.cells()) {
                    if (selected.contains(cell.key())) tint(g, cell.area(), kind == Kind.REMOVE ? 0x77555555 : 0x70CCCCCC);
                }
                return;
            }
            if (kind == Kind.CREATE) NativeBookmarks.create(selected);
            else if (kind == Kind.REMOVE) NativeBookmarks.move(selected, "", "");
            else NativeBookmarks.move(selected, origin.group(), b < a ? firstOf(origin.group()) : "");
        }

        String firstOf(String group) {
            for (String candidate : keys) if (group.equals(NativeBookmarks.groupOf(candidate))) return candidate;
            return "";
        }

        void item(GuiGraphics g, Row row, double x, double y) {
            if (row.crafting() != null) {
                if (!(bookmark instanceof RecipeBookmark<?, ?>)) return;
                if (g == null) NativeBookmarks.attach(key, row.crafting());
                else highlight(g, row);
                return;
            }
            Cell cell = page.cellAt(x, y);
            if (cell != null && key.equals(cell.key())) return;
            String before = "";
            if (cell != null) {
                var rect = cell.area();
                boolean after = x >= rect.getX() + rect.getWidth() / 2.0;
                int index = keys.indexOf(cell.key());
                if (index < 0) return;
                if (!after) before = cell.key();
                else if (index + 1 < keys.size() && row.group().equals(NativeBookmarks.groupOf(keys.get(index + 1)))) {
                    before = keys.get(index + 1);
                }
                if (before.equals(key)) return;
                if (g != null) {
                    tint(g, rect, 0x60CCCCCC);
                    int line = rect.getX() + (after ? rect.getWidth() : 0);
                    g.fill(line - 1, rect.getY(), line + 1, rect.getY() + rect.getHeight(), 0xFFEEEEEE);
                }
            } else if (g != null) highlight(g, row);
            if (g == null) NativeBookmarks.move(List.of(key), row.group(), before);
        }

        void highlight(GuiGraphics g, Row row) {
            for (Row r : page.rows()) if (r.crafting() == row.crafting() && r.group().equals(row.group())) {
                for (Cell cell : r.cells()) tint(g, cell.area(), 0x60CCCCCC);
                tint(g, r.gutter(), 0x90CCCCCC);
            }
        }

        void sort(GuiGraphics g, Row row, double y) {
            var bar = page.barFor(row);
            if (bar == null || (row.crafting() == null) != (origin.crafting() == null)) return;
            if (row.crafting() == origin.crafting() && row.group().equals(origin.group())) return;
            var rect = bar.area();
            boolean after = y >= rect.getY() + rect.getHeight() / 2.0;
            if (g != null) {
                int line = rect.getY() + (after ? rect.getHeight() : 0);
                highlight(g, row);
                g.fill(rect.getX(), line - 1, page.right(), line + 1, 0xFFEEEEEE);
            } else if (origin.crafting() != null) {
                int from = groups.indexOf(origin.crafting()), to = groups.indexOf(row.crafting());
                if (from < 0 || to < 0) return;
                RecipeTreeSession.moveGroup(origin.crafting(), to - from + (after ? 1 : 0) - (from < to ? 1 : 0));
            } else {
                String before = row.group();
                if (after) {
                    before = "";
                    boolean found = false;
                    for (String k : keys) {
                        String group = NativeBookmarks.groupOf(k);
                        if (group.equals(row.group())) found = true;
                        else if (found && !group.isEmpty()) { before = group; break; }
                    }
                }
                if (!before.equals(origin.group())) NativeBookmarks.moveGroup(origin.group(), before);
            }
        }
    }
}
