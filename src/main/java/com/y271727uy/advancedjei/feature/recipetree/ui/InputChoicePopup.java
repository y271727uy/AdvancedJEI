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

    void open(RecipeTreeNode node) {
        if (node == null || !node.hasAlternatives()) {
            return;
        }
        this.node = node;
        page = 0;
        selectedIndex = -1;
        if (node.explicitChoice()) {
            String targetKey = node.ingredientKey();
            List<ItemStack> alternatives = node.alternatives();
            for (int index = 0; index < alternatives.size(); index++) {
                if (targetKey.equals(IngredientKeys.ingredientKey(alternatives.get(index)))) {
                    selectedIndex = index;
                    page = index / PAGE_SIZE;
                    break;
                }
            }
        }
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

        int start = page * PAGE_SIZE;
        int end = Math.min(choices.size(), start + PAGE_SIZE);
        for (int index = start; index < end; index++) {
            int local = index - start;
            int slotX = panelX + 6 + local % COLUMNS * SLOT_SIZE;
            int slotY = panelY + 24 + local / COLUMNS * SLOT_SIZE;
            ItemStack choice = choices.get(index);
            boolean hovered = contains(mouseX, mouseY, slotX, slotY, 18, 18);
            boolean selected = index == selectedIndex;
            int border = selected ? 0xFF55FFAA : (hovered ? 0xFF8099FF : 0xFF707070);
            graphics.fill(slotX, slotY, slotX + 18, slotY + 18, border);
            graphics.fill(slotX + 1, slotY + 1, slotX + 17, slotY + 17, 0xFF202020);
            if (!FluidRecipeIntegration.render(graphics, choice, slotX + 1, slotY + 1)) {
                graphics.renderItem(choice, slotX + 1, slotY + 1);
            }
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

    private static void drawPageButton(
        GuiGraphics graphics,
        Font font,
        int x,
        int y,
        String text,
        boolean enabled,
        boolean hovered
    ) {
        int border = enabled && hovered ? 0xFF8099FF : 0xFF707070;
        graphics.fill(x, y, x + 16, y + 14, border);
        graphics.fill(x + 1, y + 1, x + 15, y + 13, 0xFF202020);
        graphics.drawCenteredString(font, text, x + 8, y + 3, enabled ? 0xFFFFFFFF : 0xFF666666);
    }

    boolean click(int screenWidth, int screenHeight, double mouseX, double mouseY, int button, Runnable onSelected) {
        if (button == 1) {
            node = null;
            return true;
        }
        if (button != 0) {
            return true;
        }
        int panelX = panelX(screenWidth);
        int panelY = panelY(screenHeight);
        int closeX = panelX + WIDTH - 17;
        if (contains(mouseX, mouseY, closeX, panelY + 4, 12, 12)) {
            node = null;
            return true;
        }

        int choiceIndex = hoveredIndex(screenWidth, screenHeight, mouseX, mouseY);
        List<ItemStack> choices = choices();
        if (choiceIndex >= 0 && choiceIndex < choices.size()) {
            RecipeTreeNode selectedNode = node;
            ItemStack selected = choices.get(choiceIndex);
            node = null;
            if (RecipeTreeSession.selectInput(selectedNode, selected)) {
                onSelected.run();
            }
            return true;
        }

        int footerY = panelY + HEIGHT - 18;
        if (contains(mouseX, mouseY, panelX + 7, footerY, 16, 14)) {
            setPage(page - 1);
        } else if (contains(mouseX, mouseY, panelX + WIDTH - 23, footerY, 16, 14)) {
            setPage(page + 1);
        } else if (!contains(mouseX, mouseY, panelX, panelY, WIDTH, HEIGHT)) {
            node = null;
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
