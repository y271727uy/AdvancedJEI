package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTreeNode;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.List;

final class InputChoicePopup {
    private static final int COLUMNS = 9;
    private static final int ROWS = 4;
    private static final int PAGE_SIZE = COLUMNS * ROWS;
    private static final int SLOT_SIZE = 20;
    private static final int WIDTH = COLUMNS * SLOT_SIZE + 12;
    private static final int HEIGHT = ROWS * SLOT_SIZE + 48;

    private RecipeTreeNode node;
    private int page;
    private int selectedIndex = -1;

    boolean isOpen() {
        return node != null;
    }

    void close() {
        node = null;
        selectedIndex = -1;
    }

    void open(RecipeTreeNode target) {
        if (target == null || !target.hasAlternatives()) return;
        node = target;
        selectedIndex = -1;
        if (target.explicitChoice()) {
            var options = target.alternatives();
            selectedIndex = java.util.stream.IntStream.range(0, options.size())
                .filter(i -> target.ingredientKey().equals(IngredientKeys.ingredientKey(options.get(i))))
                .findFirst().orElse(-1);
        }
        page = Math.max(0, selectedIndex) / PAGE_SIZE;
    }

    void scroll(int pages) {
        setPage(page + pages);
    }

    void render(GuiGraphics graphics, Font font, int screenWidth, int screenHeight, int mouseX, int mouseY) {
        List<ItemStack> choices = choices();
        if (choices.isEmpty()) {
            node = null;
            return;
        }
        int panelX = panelX(screenWidth);
        int panelY = panelY(screenHeight);
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 500);
        graphics.fill(0, 0, screenWidth, screenHeight, 0x78000000);
        graphics.fill(panelX - 1, panelY - 1, panelX + WIDTH + 1, panelY + HEIGHT + 1, 0xFFE0E0E0);
        graphics.fill(panelX, panelY, panelX + WIDTH, panelY + HEIGHT, 0xF0101010);
        graphics.drawCenteredString(
            font,
            Component.translatable("advancedjei.recipe_tree.input_choice.title", choices.size()),
            panelX + WIDTH / 2,
            panelY + 8,
            0xFFFFFFFF
        );

        int first = page * PAGE_SIZE;
        int count = Math.min(PAGE_SIZE, choices.size() - first);
        for (int cell = 0; cell < count; ++cell) {
            int x = panelX + 6 + SLOT_SIZE * (cell % COLUMNS);
            int y = panelY + 24 + SLOT_SIZE * (cell / COLUMNS);
            int index = first + cell;
            boolean hot = contains(mouseX, mouseY, x, y, 18, 18);
            frame(graphics, x, y, 18, 18, index == selectedIndex ? 0xFF55FFAA : border(hot));
            var item = choices.get(index);
            if (!FluidRecipeIntegration.render(graphics, item, x + 1, y + 1)) graphics.renderItem(item, x + 1, y + 1);
        }

        int footerY = panelY + HEIGHT - 18;
        int pageCount = pageCount();
        drawPageButton(graphics, font, panelX + 7, footerY, "<", page > 0,
            contains(mouseX, mouseY, panelX + 7, footerY, 16, 14));
        drawPageButton(graphics, font, panelX + WIDTH - 23, footerY, ">", page + 1 < pageCount,
            contains(mouseX, mouseY, panelX + WIDTH - 23, footerY, 16, 14));
        graphics.drawCenteredString(font, (page + 1) + "/" + pageCount,
            panelX + WIDTH / 2, footerY + 3, 0xFFD0D0D0);
        int closeX = panelX + WIDTH - 17;
        graphics.drawCenteredString(font, "x", closeX + 6, panelY + 7,
            contains(mouseX, mouseY, closeX, panelY + 4, 12, 12) ? 0xFFFF7777 : 0xFFD0D0D0);
        graphics.pose().popPose();
    }

    private static int border(boolean hot) {
        return hot ? 0xFF8099FF : 0xFF707070;
    }

    private static void frame(GuiGraphics gui, int x, int y, int w, int h, int color) {
        gui.fill(x, y, x + w, y + h, color);
        gui.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0xFF202020);
    }

    private static void drawPageButton(GuiGraphics gui, Font font, int x, int y, String glyph,
                                       boolean enabled, boolean hot) {
        frame(gui, x, y, 16, 14, border(enabled && hot));
        gui.drawCenteredString(font, glyph, x + 8, y + 3, enabled ? -1 : 0xFF666666);
    }

    boolean click(int width, int height, double x, double y, int button, Runnable changed) {
        if (button == 1) close();
        if (button != 0) return true;
        int left = panelX(width), top = panelY(height);
        int index = hoveredIndex(width, height, x, y);
        int footer = top + HEIGHT - 18;
        if (contains(x, y, left + WIDTH - 17, top + 4, 12, 12)) {
            close();
        } else if (index >= 0 && index < choices().size()) {
            var target = node;
            var item = choices().get(index);
            close();
            if (RecipeTreeSession.selectInput(target, item)) changed.run();
        } else if (contains(x, y, left + 7, footer, 16, 14)) {
            scroll(-1);
        } else if (contains(x, y, left + WIDTH - 23, footer, 16, 14)) {
            scroll(1);
        } else if (!contains(x, y, left, top, WIDTH, HEIGHT)) {
            close();
        }
        return true;
    }

    ItemStack hovered(int screenWidth, int screenHeight, double mouseX, double mouseY) {
        int index = hoveredIndex(screenWidth, screenHeight, mouseX, mouseY);
        List<ItemStack> choices = choices();
        return index >= 0 && index < choices.size() ? choices.get(index) : ItemStack.EMPTY;
    }

    private List<ItemStack> choices() {
        return node == null ? List.of() : node.alternatives();
    }

    private int hoveredIndex(int screenWidth, int screenHeight, double mouseX, double mouseY) {
        int localX = (int) mouseX - panelX(screenWidth) - 6;
        int localY = (int) mouseY - panelY(screenHeight) - 24;
        if (localX < 0 || localY < 0 || localX >= COLUMNS * SLOT_SIZE || localY >= ROWS * SLOT_SIZE) {
            return -1;
        }
        int column = localX / SLOT_SIZE;
        int row = localY / SLOT_SIZE;
        if (localX % SLOT_SIZE >= 18 || localY % SLOT_SIZE >= 18) {
            return -1;
        }
        return page * PAGE_SIZE + row * COLUMNS + column;
    }

    private int pageCount() {
        return Math.max(1, (choices().size() + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    private void setPage(int page) {
        this.page = Math.max(0, Math.min(pageCount() - 1, page));
    }

    private static int panelX(int screenWidth) {
        return (screenWidth - WIDTH) / 2;
    }

    private static int panelY(int screenHeight) {
        return (screenHeight - HEIGHT) / 2;
    }

    private static boolean contains(double mouseX, double mouseY, int x, int y, int width, int height) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }
}
