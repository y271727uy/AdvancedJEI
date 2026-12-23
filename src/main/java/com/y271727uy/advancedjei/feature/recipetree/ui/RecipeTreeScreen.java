package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.advancedjei.input.AdvancedKeys;
import com.mojang.blaze3d.platform.InputConstants;

import com.y271727uy.advancedjei.feature.recipetree.core.model.Analysis;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Cost;
import com.y271727uy.advancedjei.feature.recipetree.core.lookup.RecipeLookup;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTreeNode;

import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;
import com.y271727uy.advancedjei.feature.ingredientdirectory.ui.DirectoryViewer;
import com.y271727uy.advancedjei.feature.recipetree.bookmark.RecipeTreeFavorites;
import com.y271727uy.advancedjei.feature.recipetree.core.RecipeTreeSession;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import com.y271727uy.advancedjei.feature.recipetree.integration.JeiTooltipIntegration;
import com.y271727uy.advancedjei.feature.recipetree.transfer.RecipeTreeTransfer;

import com.y271727uy.advancedjei.config.Config;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.common.gui.JeiTooltip;
import mezz.jei.common.util.ImmutableRect2i;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** EMI-style viewer and crafting assistant for the active JEI recipe tree. */
public final class RecipeTreeScreen extends Screen {
    private static final int RECIPE_NODE_WIDTH = 44;
    private static final int LEAF_NODE_WIDTH = 18;
    private static final int NODE_HEIGHT = 22;
    /** The transfer marker uses the same 7x7 glyph as the candidate marker. */
    private static final int TRANSFER_BUTTON_SIZE = 7;
    private static final int X_SPACING = 54;
    private static final int Y_SPACING = 44;
    private static final int COST_SPACING = 8;

    private final Screen parent;
    private final List<RecipeTreeNode> visibleNodes = new ArrayList<>();
    private final List<RenderCost> costs = new ArrayList<>();
    private float zoom = 1.0f;
    private float offsetX;
    private float offsetY;
    private boolean dragging;
    private int maxDepth;
    private int costY;
    private int costCenterX;
    private int modeX;
    private int modeY;
    private int batchX;
    private int batchY;
    private int batchWidth;
    private boolean hasLeftovers;
    private ImmutableRect2i globalButtonArea = ImmutableRect2i.EMPTY;
    private int refreshTicks;
    private final InputChoicePopup inputChoice = new InputChoicePopup();
    private RecipeTree pendingRemoval;
    private long confirmUntil;
    private boolean clearKeyHeld;

    private boolean confirmRemoval(RecipeTree tree) {
        if (tree == null || !tree.craftingMode()) return true;
        long now = net.minecraft.Util.getMillis();
        if (pendingRemoval == tree && now < confirmUntil) {
            pendingRemoval = null;
            return true;
        }
        pendingRemoval = tree;
        confirmUntil = now + 3000;
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.translatable("advancedjei.chain.tree_confirm"), true);
        return false;
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if (AdvancedKeys.CLEAR.matches(keyCode, scanCode)) clearKeyHeld = false;
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    private RecipeTreeScreen(Screen parent) {
        super(Component.translatable("advancedjei.recipe_tree.title"));
        this.parent = parent;
    }

    public static void openFromRecipeButton(IRecipeLayoutDrawable<?> layout) {
        if (!Config.RECIPE_TREE_ENABLED.get()) {
            return;
        }
        if (RecipeTreeSession.canResolve(layout) && RecipeTreeSession.resolve(layout)) {
            returnToTree();
            return;
        }
        if (RecipeTreeSession.setGoal(layout)) {
            openCurrent(Minecraft.getInstance().screen);
        }
    }

    public static void openCurrent(Screen parent) {
        if (Config.RECIPE_TREE_ENABLED.get()) {
            RecipeTreeScreen screen = new RecipeTreeScreen(parent);
            Minecraft.getInstance().setScreen(screen);
        }
    }

    public static void returnToTree() {
        Screen parent = RecipeTreeSession.takeResolutionParent();
        if (parent instanceof RecipeTreeScreen) {
            Minecraft.getInstance().setScreen(parent);
        } else {
            openCurrent(Minecraft.getInstance().screen);
        }
    }

    /** The JEI/container screen underneath this tree, if one exists. */
    public Screen parentScreen() {
        return parent;
    }

    @Override
    protected void init() {
        RecipeTreeSession.cancelResolution();
        globalButtonArea = new ImmutableRect2i(6, height - 26, 20, 20);
        rebuildLayout(true);
    }

    @Override
    public void tick() {
        if (!Config.RECIPE_TREE_ENABLED.get()) {
            onClose();
            return;
        }
        RecipeTree tree = RecipeTreeSession.tree();
        if (tree != null && ++refreshTicks >= 10) {
            refreshTicks = 0;

            tree.refreshCycleAnalysis();
            if (tree.craftingMode()) {
                rebuildCosts(tree.analyze());
                RecipeTreeFavorites.refreshNow();
            }
        }
    }

    private void rebuildLayout(boolean recenter) {
        visibleNodes.clear();
        costs.clear();
        RecipeTree tree = RecipeTreeSession.tree();
        if (tree == null) {
            inputChoice.close();
            costCenterX = 0;
            offsetX = 0;
            offsetY = 0;
            return;
        }

        Analysis analysis = tree.analyze();
        tree.refreshCycleAnalysis();
        int[] nextLeaf = {0};
        maxDepth = 0;
        layoutNode(tree.root(), 0, nextLeaf);
        costCenterX = tree.root().x();

        costY = (maxDepth + 1) * Y_SPACING + 38;
        int totalWidth = font.width(Component.translatable("advancedjei.recipe_tree.total_cost"));
        modeX = costCenterX + totalWidth / 2 + 6;
        modeY = costY - 22;
        String batches = "x" + TreeAmounts.label(tree.batches());
        batchX = tree.root().x() + nodeWidth(tree.root()) / 2 + 6;
        batchY = tree.root().y() - 11;
        batchWidth = font.width(batches) + 12;
        rebuildCosts(analysis);
        if (recenter) {
            fitViewToContent();
        }
    }

    private static boolean hasVisibleInputs(RecipeTreeNode node) {
        return node.duplicatesTemplate() ? node.children().stream().anyMatch(child -> child.amount().signum() > 0)
            : !node.children().isEmpty();
    }

    private int layoutNode(RecipeTreeNode node, int depth, int[] nextLeaf) {
        maxDepth = Math.max(maxDepth, depth);
        visibleNodes.add(node);
        if (!node.expanded() || !hasVisibleInputs(node)) {
            int x = nextLeaf[0]++ * X_SPACING;
            node.setPosition(x, depth * Y_SPACING);
            return x;
        }

        int first = Integer.MAX_VALUE;
        int last = Integer.MIN_VALUE;
        for (RecipeTreeNode child : node.children()) {
            if (node.duplicatesTemplate() && child.amount().isZero()) continue;
            int x = layoutNode(child, depth + 1, nextLeaf);
            first = Math.min(first, x);
            last = Math.max(last, x);
        }
        int x = (first + last) / 2;
        node.setPosition(x, depth * Y_SPACING);
        return x;
    }

    private void rebuildCosts(Analysis analysis) {
        costs.clear();
        addCostRow(analysis.costs(), costY, false);
        List<Cost> leftovers = analysis.leftovers();
        hasLeftovers = !leftovers.isEmpty();
        addCostRow(leftovers, costY + 40, true);
    }

    private void addCostRow(List<Cost> entries, int y, boolean leftover) {
        int x = 0;
        List<RenderCost> row = new ArrayList<>(entries.size());
        for (Cost cost : entries) {
            String amount = RecipeTreeFormat.costText(cost, leftover);
            int color = leftover ? 0xFFFFFFFF : RecipeTreeFormat.costColor(cost);
            RenderCost renderCost = new RenderCost(cost, x, y, leftover, amount, color);
            row.add(renderCost);
            int amountWidth = Math.min(16, font.width(amount));
            x += 16 + COST_SPACING + Math.max(0, amountWidth - 8);
        }
        int offset = row.isEmpty() ? 0 : (x - COST_SPACING) / 2;
        for (RenderCost cost : row) {
            costs.add(new RenderCost(cost.cost, cost.x - offset + costCenterX, cost.y, cost.leftover,
                cost.amountText, cost.amountColor));
        }
    }

    /** Fit the initial view to the complete tree, labels, and cost rows. */
    private void fitViewToContent() {
        if (visibleNodes.isEmpty()) {
            zoom = 1.0f;
            offsetX = 0;
            offsetY = 0;
            return;
        }

        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (RecipeTreeNode node : visibleNodes) {
            int halfWidth = nodeWidth(node) / 2;
            minX = Math.min(minX, node.x() - halfWidth);
            maxX = Math.max(maxX, node.x() + halfWidth);
            minY = Math.min(minY, node.y() - NODE_HEIGHT / 2);
            maxY = Math.max(maxY, node.y() + NODE_HEIGHT / 2);
        }

        int titleWidth = font.width(Component.translatable("advancedjei.recipe_tree.total_cost"));
        minX = Math.min(minX, costCenterX - titleWidth / 2);
        maxX = Math.max(maxX, costCenterX + titleWidth / 2);
        minY = Math.min(minY, costY - 18);
        maxY = Math.max(maxY, costY + 8);
        if (costs.stream().anyMatch(RenderCost::leftover)) {
            int leftoversWidth = font.width(Component.translatable("advancedjei.recipe_tree.leftovers"));
            minX = Math.min(minX, costCenterX - leftoversWidth / 2);
            maxX = Math.max(maxX, costCenterX + leftoversWidth / 2);
            maxY = Math.max(maxY, costY + 48);
        }
        for (RenderCost cost : costs) {
            String text = RecipeTreeFormat.costText(cost.cost, cost.leftover);
            int textWidth = Math.min(16, font.width(text));
            minX = Math.min(minX, cost.x + 17 - textWidth);
            maxX = Math.max(maxX, cost.x + 17);
            minY = Math.min(minY, cost.y);
            maxY = Math.max(maxY, cost.y + 16);
        }
        minX = Math.min(minX, modeX);
        maxX = Math.max(maxX, modeX + 16);
        minY = Math.min(minY, modeY);
        maxY = Math.max(maxY, modeY + 16);
        minX = Math.min(minX, batchX);
        maxX = Math.max(maxX, batchX + batchWidth + 6);
        minY = Math.min(minY, batchY);
        maxY = Math.max(maxY, batchY + 22);

        float contentPadding = 20.0f;
        float contentWidth = Math.max(1, maxX - minX + contentPadding * 2.0f);
        float contentHeight = Math.max(1, maxY - minY + contentPadding * 2.0f);
        float availableWidth = Math.max(1, width - 24);
        float availableHeight = Math.max(1, height - 24);
        // Very wide/deep trees must still fit on the first frame.  Users can
        // zoom back in after opening, but clipping the initial view hides the
        // active root and makes the saved crafting tree hard to recover.
        // Keep compact trees at their natural size. Enlarging a small tree to
        // fill the entire window makes every newly opened view feel displaced.
        zoom = Math.max(0.10f, Math.min(1.0f,
            Math.min(availableWidth / contentWidth, availableHeight / contentHeight)));
        offsetX = -(minX + maxX) / 2.0f;
        offsetY = -(minY + maxY) / 2.0f;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xDD000000);
        RecipeTree tree = RecipeTreeSession.tree();
        int treeMouseX = treeMouseX(mouseX);
        int treeMouseY = treeMouseY(mouseY);
        RecipeTreeNode hovered = (tree == null || inputChoice.isOpen())
            ? null
            : hoveredNodeAt(treeMouseX, treeMouseY);
        if (tree == null) {
            renderWelcome(graphics);
        } else {
            graphics.pose().pushPose();
            // Offsets are expressed in tree coordinates. Applying them after
            // scaling keeps fitting, dragging and hit testing in one system.
            graphics.pose().translate(width / 2.0f, height / 2.0f, 0);
            graphics.pose().scale(zoom, zoom, 1.0f);
            graphics.pose().translate(offsetX, offsetY, 0);

            for (RecipeTreeNode node : visibleNodes) {
                if (node.expanded()) {
                    for (RecipeTreeNode child : node.children()) {
                        if (node.duplicatesTemplate() && child.amount().isZero()) continue;
                        drawConnection(graphics, node, child);
                    }
                }
            }
            for (RecipeTreeNode node : visibleNodes) {
                drawNode(graphics, node, node == hovered);
            }

            graphics.drawCenteredString(
                font,
                Component.translatable("advancedjei.recipe_tree.total_cost"),
                costCenterX,
                costY - 18,
                0xFFFFFF
            );
            if (hasLeftovers) {
                graphics.drawCenteredString(
                    font,
                    Component.translatable("advancedjei.recipe_tree.leftovers"),
                    costCenterX,
                    costY + 22,
                    0xFFFFFF
                );
            }
            drawModeButton(graphics, tree, treeMouseX, treeMouseY);
            drawBatchLabel(graphics, tree, treeMouseX, treeMouseY);
            for (RenderCost cost : costs) {
                drawCost(graphics, cost);
            }
            graphics.pose().popPose();
        }

        RecipeTreeCycleTooltip.drawSummary(graphics, font, tree);
        drawHelp(graphics, mouseX, mouseY);
        if (inputChoice.isOpen()) {
            inputChoice.render(graphics, font, width, height, mouseX, mouseY);
        }
        RecipeTreeIcons.drawGlobalButton(graphics, globalButtonArea,
            isGlobalTreeButton(mouseX, mouseY), tree != null);
        renderHoverTooltip(graphics, hovered, treeMouseX, treeMouseY, mouseX, mouseY);
    }

    private void renderWelcome(GuiGraphics graphics) {
        graphics.drawCenteredString(font, title, width / 2, height / 2 - 36, 0xFFFFFF);
        graphics.drawCenteredString(
            font,
            Component.translatable("advancedjei.recipe_tree.empty"),
            width / 2,
            height / 2 - 12,
            0xBFD0D0D0
        );
    }

    private void drawConnection(GuiGraphics graphics, RecipeTreeNode parent, RecipeTreeNode child) {
        int y1 = parent.y() + NODE_HEIGHT / 2;
        int y2 = child.y() - NODE_HEIGHT / 2;
        int middle = (y1 + y2) / 2;
        int color = RecipeTreeFormat.lineColor(parent, false);
        graphics.fill(parent.x(), y1, parent.x() + 1, middle + 1, color);
        graphics.fill(child.x(), middle, child.x() + 1, y2 + 1, color);
        graphics.fill(Math.min(parent.x(), child.x()), middle, Math.max(parent.x(), child.x()) + 1, middle + 1, color);
    }

    private void drawNode(GuiGraphics graphics, RecipeTreeNode node, boolean hovered) {
        int width = nodeWidth(node);
        int left = node.x() - width / 2;
        int top = node.y() - NODE_HEIGHT / 2;
        if (node.recipe() != null) {
            int border = node.cycle() ? 0xFFFF5555 : RecipeTreeFormat.lineColor(node, hovered);
            graphics.fill(left, top, left + width, top + 1, border);
            graphics.fill(left, top + NODE_HEIGHT - 1, left + width, top + NODE_HEIGHT, border);
            graphics.fill(left, top, left + 1, top + NODE_HEIGHT, border);
            graphics.fill(left + width - 1, top, left + width, top + NODE_HEIGHT, border);

            IDrawable icon = node.recipe().ref().category().getIcon();
            if (icon != null) {
                icon.draw(graphics, left + 3, top + 3);
            } else {
                drawCategoryFallback(graphics, left + 3, top + 3, border);
            }
        }

        if (node.recipe() == null && node.cycle()) {
            graphics.renderOutline(left, top, width, NODE_HEIGHT, 0xFFFF5555);
        }
        int itemX = node.recipe() == null ? node.x() - 8 : left + 24;
        int itemY = node.y() - 8;
        ItemStack stack = node.stack();
        if (!FluidRecipeIntegration.render(graphics, stack, itemX, itemY)) {
            graphics.renderItem(stack, itemX, itemY);
        }
        drawAmount(graphics, RecipeTreeFormat.formatNodeAmount(stack, node.amount()), itemX, itemY, RecipeTreeFormat.amountColor(node));
        if (node.hasAlternatives()) {
            drawAlternativeMarker(graphics, node, itemX, itemY);
        }
        if (node.recipe() != null) {
            drawTransferButton(graphics, left, top);
        }

        if (node.recipe() != null && hasVisibleInputs(node)) {
            int markerColor = node.expanded() ? 0xFFFFFFFF : 0xFF80A8FF;
            graphics.fill(node.x() - 1, top + NODE_HEIGHT, node.x() + 2, top + NODE_HEIGHT + 3, markerColor);
        }
    }

    private void drawAlternativeMarker(GuiGraphics graphics, RecipeTreeNode node, int itemX, int itemY) {
        int x = itemX + 10;
        int y = itemY - 2;
        int color = node.explicitChoice() ? 0xFF55FFAA : 0xFF80A8FF;
        drawPlusMarker(graphics, x, y, color);
    }

    /** Draws the small plus glyph used by both candidate and transfer actions. */
    private void drawPlusMarker(GuiGraphics graphics, int x, int y, int color) {
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 400);
        graphics.fill(x, y, x + 7, y + 7, 0xE0202020);
        graphics.fill(x + 1, y + 3, x + 6, y + 4, color);
        graphics.fill(x + 3, y + 1, x + 4, y + 6, color);
        graphics.pose().popPose();
    }

    private void drawTransferButton(
        GuiGraphics graphics,
        int left,
        int top
    ) {
        // The transfer action belongs to the work-block/category icon, not
        // to the output item area on the right side of the recipe node.
        int x = left + 2 + 18 - TRANSFER_BUTTON_SIZE - 1;
        int y = top + 2 + 18 - TRANSFER_BUTTON_SIZE - 1;
        // Keep this visually identical to the candidate-selection marker.
        drawPlusMarker(graphics, x, y, 0xFF80A8FF);
    }

    private void drawCategoryFallback(GuiGraphics graphics, int x, int y, int color) {
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                graphics.fill(x + column * 5, y + row * 5, x + column * 5 + 3, y + row * 5 + 3, color);
            }
        }
    }

    private void drawModeButton(GuiGraphics graphics, RecipeTree tree, int treeMouseX, int treeMouseY) {
        boolean hovered = containsTreeArea(treeMouseX, treeMouseY, modeX, modeY, 16, 16);
        int color = hovered ? 0xFF8099FF : 0xFFFFFFFF;
        graphics.fill(modeX + 2, modeY + 11, modeX + 13, modeY + 13, color);
        graphics.fill(modeX + 4, modeY + 8, modeX + 7, modeY + 13, color);
        graphics.fill(modeX + 7, modeY + 4, modeX + 10, modeY + 11, color);
        graphics.fill(modeX + 9, modeY + 2, modeX + 14, modeY + 5, color);
        if (tree.craftingMode()) {
            graphics.fill(modeX + 1, modeY + 1, modeX + 3, modeY + 7, 0xFF30CC88);
            graphics.fill(modeX + 2, modeY + 5, modeX + 5, modeY + 7, 0xFF30CC88);
        }
    }

    private void drawBatchLabel(GuiGraphics graphics, RecipeTree tree, int treeMouseX, int treeMouseY) {
        int color = containsTreeArea(treeMouseX, treeMouseY, batchX, batchY, batchWidth, 22)
            ? 0xFF8099FF
            : 0xFFFFFFFF;
        graphics.drawString(font, "x" + TreeAmounts.label(tree.batches()), batchX + 6, batchY + 7, color, true);
    }

    private void drawCost(GuiGraphics graphics, RenderCost renderCost) {
        ItemStack stack = renderCost.cost.stack();
        if (!FluidRecipeIntegration.render(graphics, stack, renderCost.x, renderCost.y)) {
            graphics.renderItem(stack, renderCost.x, renderCost.y);
        }
        drawAmount(
            graphics,
            renderCost.amountText,
            renderCost.x,
            renderCost.y,
            renderCost.amountColor
        );
    }

    private void drawAmount(GuiGraphics graphics, String text, int itemX, int itemY, int color) {
        if (text.isEmpty()) {
            return;
        }
        int textWidth = Math.max(1, font.width(text));
        float scale = Math.min(1.0f, 16.0f / textWidth);
        graphics.pose().pushPose();
        graphics.pose().translate(itemX + 17, itemY + 9, 300);
        graphics.pose().scale(scale, scale, 1.0f);
        graphics.drawString(font, text, -textWidth, 0, color, true);
        graphics.pose().popPose();
    }

    private void drawHelp(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = width - 18;
        int y = height - 18;
        int color = contains(mouseX, mouseY, x, y, 16, 16) ? 0xFF8099FF : 0xFFFFFFFF;
        graphics.drawCenteredString(font, "?", x + 8, y + 4, color);
        if (contains(mouseX, mouseY, x, y, 16, 16)) {
            graphics.renderTooltip(
                font,
                font.split(Component.translatable("advancedjei.recipe_tree.help",
                    AdvancedKeys.GROUP_FOLD.getTranslatedKeyMessage(), AdvancedKeys.GROUP_TREE.getTranslatedKeyMessage(),
                    Minecraft.getInstance().options.keyInventory.getTranslatedKeyMessage(),
                    AdvancedKeys.CLEAR.getTranslatedKeyMessage(), AdvancedKeys.CENTER.getTranslatedKeyMessage()), Math.min(280, width - 30)),
                mouseX,
                mouseY
            );
        }
    }

    private void renderHoverTooltip(
        GuiGraphics graphics,
        RecipeTreeNode node,
        int treeMouseX,
        int treeMouseY,
        int mouseX,
        int mouseY
    ) {
        if (isGlobalTreeButton(mouseX, mouseY)) {
            graphics.renderTooltip(font, List.of(
                Component.translatable("advancedjei.recipe_tree.global_button"),
                Component.translatable(RecipeTreeSession.tree() == null
                    ? "advancedjei.recipe_tree.empty_hint"
                    : "advancedjei.recipe_tree.global_button.clear")
            ), Optional.empty(), mouseX, mouseY);
            return;
        }
        if (inputChoice.isOpen()) {
            ItemStack choice = inputChoice.hovered(width, height, mouseX, mouseY);
            if (!choice.isEmpty()) {
                graphics.pose().pushPose();
                graphics.pose().translate(0, 0, 700);
                if (!FluidRecipeIntegration.renderTooltip(graphics, choice, mouseX, mouseY)) {
                    graphics.renderTooltip(font, choice, mouseX, mouseY);
                }
                graphics.pose().popPose();
            }
            return;
        }
        if (node != null) {
            if (isTransferArea(node, mouseX, mouseY)) {
                graphics.renderTooltip(
                    font,
                    Component.translatable("advancedjei.recipe_tree.transfer"),
                    mouseX,
                    mouseY
                );
            } else if (node.isOutputChoice() && isAlternativeArea(node, mouseX, mouseY)) {
                graphics.renderTooltip(
                    font,
                    Component.translatable("advancedjei.recipe_tree.output_choice", node.alternatives().size()),
                    mouseX,
                    mouseY
                );
            } else if (isAlternativeArea(node, mouseX, mouseY)) {
                String key = node.explicitChoice()
                    ? "advancedjei.recipe_tree.input_choice.selected"
                    : "advancedjei.recipe_tree.input_choice";
                graphics.renderTooltip(font, Component.translatable(key, node.alternatives().size()), mouseX, mouseY);
            } else if (node.cycle()) {
                RecipeTreeCycleTooltip.render(graphics, font, RecipeTreeSession.tree(), node, mouseX, mouseY);
            } else if ((hasUnfixedAlternatives(node) || node.isOutputChoice()) && isItemArea(node, mouseX, mouseY)) {
                renderAlternativeTooltip(graphics, node, mouseX, mouseY);
            } else if (isCategoryArea(node, mouseX, mouseY) && node.recipe() != null) {
                graphics.renderTooltip(font, node.recipe().ref().category().getTitle(), mouseX, mouseY);
            } else {
                if (!FluidRecipeIntegration.renderTooltip(graphics, node.stack(), mouseX, mouseY)) {
                    graphics.renderTooltip(font, node.stack(), mouseX, mouseY);
                }
            }
            return;
        }
        RecipeTree tree = RecipeTreeSession.tree();
        if (tree != null && containsTreeArea(treeMouseX, treeMouseY, batchX, batchY, batchWidth, 22)) {
            graphics.renderTooltip(font, Component.translatable("advancedjei.recipe_tree.batch", TreeAmounts.full(tree.batches())), mouseX, mouseY);
        } else if (tree != null && containsTreeArea(treeMouseX, treeMouseY, modeX, modeY, 16, 16)) {
            String key = tree.craftingMode()
                ? "advancedjei.recipe_tree.mode.craft"
                : "advancedjei.recipe_tree.mode.view";
            graphics.renderTooltip(font, Component.translatable(key), mouseX, mouseY);
        } else {
            for (RenderCost cost : costs) {
                if (containsTreeArea(treeMouseX, treeMouseY, cost.x, cost.y, 16, 16)) {
                    if (!FluidRecipeIntegration.renderTooltip(graphics, cost.cost.stack(), mouseX, mouseY)) {
                        graphics.renderTooltip(font, cost.cost.stack(), mouseX, mouseY);
                    }
                    return;
                }
            }
        }
    }

    /** Render the same rich tag/candidate tooltip used by JEI recipe slots. */
    private void renderAlternativeTooltip(
        GuiGraphics graphics,
        RecipeTreeNode node,
        int mouseX,
        int mouseY
    ) {
        IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime == null || node == null) {
            if (node == null || !FluidRecipeIntegration.renderTooltip(graphics, node.stack(), mouseX, mouseY)) {
                graphics.renderTooltip(font, node == null ? ItemStack.EMPTY : node.stack(), mouseX, mouseY);
            }
            return;
        }

        ItemStack source = node.stack();
        ItemStack displayed = source.getCount() == 1 ? source : FluidRecipeIntegration.copyWithDisplay(source);
        if (displayed != source) {
            displayed.setCount(1);
        }
        var manager = runtime.getIngredientManager();
        var typed = FluidRecipeIntegration.toTyped(manager, displayed);
        if (typed.isEmpty()) {
            if (!FluidRecipeIntegration.renderTooltip(graphics, displayed, mouseX, mouseY)) {
                graphics.renderTooltip(font, displayed, mouseX, mouseY);
            }
            return;
        }

        JeiTooltip tooltip = new JeiTooltip();
        JeiTooltipIntegration.addIngredientTooltip(tooltip, manager, typed.get());
        JeiTooltipIntegration.addAlternatives(tooltip, runtime, node.alternatives());
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 700);
        tooltip.draw(graphics, mouseX, mouseY);
        graphics.pose().popPose();
    }

    private RecipeTreeNode hoveredNode(double mouseX, double mouseY) {
        return hoveredNodeAt(treeMouseX(mouseX), treeMouseY(mouseY));
    }

    private RecipeTreeNode hoveredNodeAt(int treeX, int treeY) {
        for (RecipeTreeNode node : visibleNodes) {
            int width = nodeWidth(node);
            if (containsTreeArea(treeX, treeY, node.x() - width / 2, node.y() - NODE_HEIGHT / 2, width, NODE_HEIGHT)) {
                return node;
            }
        }
        return null;
    }

    private boolean isCategoryArea(RecipeTreeNode node, double mouseX, double mouseY) {
        if (node.recipe() == null) {
            return false;
        }
        int[] point = treeMouse(mouseX, mouseY);
        int left = node.x() - nodeWidth(node) / 2;
        return containsTreeArea(point[0], point[1], left + 2, node.y() - 9, 18, 18);
    }

    private boolean isAlternativeArea(RecipeTreeNode node, double mouseX, double mouseY) {
        if (!node.hasAlternatives()) {
            return false;
        }
        int[] point = treeMouse(mouseX, mouseY);
        int width = nodeWidth(node);
        int left = node.x() - width / 2;
        int itemX = node.recipe() == null ? node.x() - 8 : left + 24;
        int itemY = node.y() - 8;
        return containsTreeArea(point[0], point[1], itemX + 10, itemY - 2, 7, 7);
    }

    private boolean isTransferArea(RecipeTreeNode node, double mouseX, double mouseY) {
        if (node == null || node.recipe() == null) {
            return false;
        }
        int[] point = treeMouse(mouseX, mouseY);
        int width = nodeWidth(node);
        int left = node.x() - width / 2;
        int top = node.y() - NODE_HEIGHT / 2;
        int x = left + 2 + 18 - TRANSFER_BUTTON_SIZE - 1;
        int y = top + 2 + 18 - TRANSFER_BUTTON_SIZE - 1;
        return containsTreeArea(point[0], point[1], x, y, TRANSFER_BUTTON_SIZE, TRANSFER_BUTTON_SIZE);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (treeShortcut(InputConstants.Type.MOUSE.getOrCreate(button))) return true;
        // The full-screen tree owns its return/clear button independently of JEI overlays.
        if (isGlobalTreeButton(mouseX, mouseY)) {
            if (button == 1) {
                if (!confirmRemoval(RecipeTreeSession.tree())) return true;
                RecipeTreeSession.clear();
                onClose();
                return true;
            }
            if (button == 0) {
                onClose();
                return true;
            }
        }
        if (inputChoice.isOpen()) {
            return inputChoice.click(width, height, mouseX, mouseY, button, () -> rebuildLayout(false));
        }
        RecipeTree tree = RecipeTreeSession.tree();
        int[] point = treeMouse(mouseX, mouseY);
        if (tree != null && containsTreeArea(point[0], point[1], modeX, modeY, 16, 16)) {
            if (!confirmRemoval(tree)) return true;
            RecipeTreeSession.setCraftingMode(!tree.craftingMode());
            rebuildLayout(false);
            RecipeTreeFavorites.refreshNow();
            return true;
        }
        if (tree != null && containsTreeArea(point[0], point[1], batchX, batchY, batchWidth, 22)) {
            tree.setBatches(tree.idealBatch());
            RecipeTreeSession.savePersistentState();
            rebuildLayout(false);
            RecipeTreeFavorites.refreshNow();
            return true;
        }

        RecipeTreeNode node = hoveredNode(mouseX, mouseY);
        if (node != null) {
            if (button == 0 && isTransferArea(node, mouseX, mouseY)) {
                boolean maxTransfer = hasShiftDown();
                tree.directTransferStep(node).ifPresent(step -> {
                    RecipeTreeTransfer.transfer(step, false, maxTransfer);
                });
                // JEI closes its recipe GUI after pressing +. Keep the same
                // behavior even when the node has no transferable inputs or
                // the handler reports an error.
                if (Minecraft.getInstance().screen == this) {
                    onClose();
                }
                return true;
            }
            if (isAlternativeArea(node, mouseX, mouseY)) {
                if (button == 0) {
                    chooseInput(node);
                } else if (button == 1) {
                    RecipeTreeSession.clearInputSelection(node);
                    rebuildLayout(false);
                }
                return true;
            }
            if (button == 1) {
                if (hasShiftDown()) {
                    RecipeTreeSession.clearResolution(node);
                    rebuildLayout(false);
                } else if (!node.children().isEmpty()) {
                    node.setExpanded(!node.expanded());
                    rebuildLayout(false);
                }
                return true;
            }
            if (button == 0) {
                if (!hasShiftDown() && hasUnfixedAlternatives(node)
                    && !node.isOutputChoice() && isItemArea(node, mouseX, mouseY)) {
                    showCandidateDirectory(node);
                } else if (isCategoryArea(node, mouseX, mouseY) && node.recipe() != null) {
                    showExactRecipe(node);
                } else if (hasShiftDown()) {
                     // Shift-clicking a canvas node only resolves its first
                     // non-excluded candidate. Recursive crafting is
                     // deliberately owned by the synthetic recipe bookmark.
                    if (RecipeTreeSession.autoResolve(node)) {
                        rebuildLayout(false);
                    }
                } else {
                    chooseRecipe(node);
                }
                return true;
            }
        }
        if (button == 0 || button == 2) {
            dragging = true;
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private boolean isGlobalTreeButton(double mouseX, double mouseY) {
        return mouseX >= 6 && mouseX < 26
            && mouseY >= height - 26 && mouseY < height - 6;
    }

    private void chooseInput(RecipeTreeNode node) {
        inputChoice.open(node);
    }

    private boolean hasUnfixedAlternatives(RecipeTreeNode node) {
        return node != null && node.hasAlternatives() && !node.explicitChoice();
    }

    private boolean isItemArea(RecipeTreeNode node, double mouseX, double mouseY) {
        int[] point = treeMouse(mouseX, mouseY);
        int width = nodeWidth(node);
        int left = node.x() - width / 2;
        int itemX = node.recipe() == null ? node.x() - 8 : left + 24;
        int itemY = node.y() - 8;
        return containsTreeArea(point[0], point[1], itemX, itemY, 16, 16);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void showCandidateDirectory(RecipeTreeNode node) {
        IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime == null || node == null) {
            return;
        }
        List<mezz.jei.api.ingredients.ITypedIngredient<?>> typed = new ArrayList<>();
        for (ItemStack alternative : node.alternatives()) {
            ItemStack stack = FluidRecipeIntegration.copyWithDisplay(alternative);
            stack.setCount(1);
            FluidRecipeIntegration.toTyped(runtime.getIngredientManager(), stack)
                .ifPresent(typed::add);
        }
        DirectoryViewer.show(runtime.getRecipesGui(), typed);
    }

    private void chooseRecipe(RecipeTreeNode node) {
        IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime == null || node.stack().isEmpty()) {
            return;
        }
        Optional<? extends IFocus<?>> fluidFocus = FluidRecipeIntegration.createOutputFocus(runtime, node.stack());
        Optional<IFocus<ItemStack>> itemFocus = fluidFocus.isPresent()
            ? Optional.empty()
            : RecipeLookup.createOutputFocus(runtime, node.stack());
        IFocus<?> focus = fluidFocus.isPresent()
            ? fluidFocus.get()
            : itemFocus.orElse(null);
        if (focus == null) {
            return;
        }
        RecipeTreeSession.beginResolution(node, this);
        runtime.getRecipesGui().show(List.of(focus));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void showExactRecipe(RecipeTreeNode node) {
        IJeiRuntime runtime = DirectoryRecipePlugin.getJeiRuntime();
        if (runtime == null || node.recipe() == null) {
            return;
        }
        runtime.getRecipesGui().showRecipes(
            (mezz.jei.api.recipe.category.IRecipeCategory) node.recipe().ref().category(),
            List.of(node.recipe().ref().recipe()),
            List.<IFocus<?>>of()
        );
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (AdvancedKeys.CLEAR.matchesMouse(button)) clearKeyHeld = false;
        dragging = false;
        if (inputChoice.isOpen()) {
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (inputChoice.isOpen()) {
            return true;
        }
        if (dragging && (button == 0 || button == 2)) {
            offsetX += (float) (dragX / zoom);
            offsetY += (float) (dragY / zoom);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollY) {
        if (inputChoice.isOpen() && scrollY != 0) {
            inputChoice.scroll(scrollY < 0 ? 1 : -1);
            return true;
        }
        RecipeTree tree = RecipeTreeSession.tree();
        int[] point = treeMouse(mouseX, mouseY);
        if (tree != null && containsTreeArea(point[0], point[1], batchX, batchY, batchWidth, 22) && scrollY != 0) {
            PlannerAmount batches = tree.batches();
            if (hasControlDown()) {
                // Halving rounds up.
                batches = scrollY > 0 ? batches.multiply(2) : batches.ceilDiv(PlannerAmount.of(2));
            } else {
                int step = hasShiftDown() ? 16 : 1;
                batches = batches.add(scrollY > 0 ? step : -step);
            }
            tree.setBatches(batches);
            RecipeTreeSession.savePersistentState();
            rebuildLayout(false);
            RecipeTreeFavorites.refreshNow();
            return true;
        }
        if (scrollY != 0) {
            float oldZoom = zoom;
            float newZoom = Math.max(0.10f, Math.min(2.5f, zoom + (scrollY > 0 ? 0.1f : -0.1f)));
            if (newZoom != oldZoom) {
                // Preserve the tree coordinate under the cursor while zooming.
                float treeX = (float) ((mouseX - width / 2.0) / oldZoom - offsetX);
                float treeY = (float) ((mouseY - height / 2.0) / oldZoom - offsetY);
                zoom = newZoom;
                offsetX = (float) ((mouseX - width / 2.0) / newZoom - treeX);
                offsetY = (float) ((mouseY - height / 2.0) / newZoom - treeY);
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (inputChoice.isOpen() && keyCode == 256) {
            inputChoice.close();
            return true;
        }
        if (keyCode == 256 || Minecraft.getInstance().options.keyInventory.matches(keyCode, scanCode)) {
            onClose();
            return true;
        }
        return treeShortcut(InputConstants.getKey(keyCode, scanCode)) || super.keyPressed(keyCode, scanCode, modifiers);
    }

    private boolean treeShortcut(InputConstants.Key key) {
        if (AdvancedKeys.CENTER.pressed(key)) {
            rebuildLayout(true);
            return true;
        }
        if (AdvancedKeys.CLEAR.pressed(key)) {
            if (clearKeyHeld) return true;
            clearKeyHeld = true;
            if (!confirmRemoval(RecipeTreeSession.tree())) return true;
            RecipeTreeSession.clear();
            onClose();
            return true;
        }
        return false;
    }

    @Override
    public void onClose() {
        RecipeTreeSession.cancelResolution();
        RecipeTreeSession.restoreCraftingTree();
        if (parent != null) {
            Minecraft.getInstance().setScreen(parent);
        } else {
            super.onClose();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private int treeMouseX(double mouseX) {
        return (int) ((mouseX - width / 2.0) / zoom - offsetX);
    }

    private int treeMouseY(double mouseY) {
        return (int) ((mouseY - height / 2.0) / zoom - offsetY);
    }

    private int[] treeMouse(double mouseX, double mouseY) {
        return new int[] {
            treeMouseX(mouseX),
            treeMouseY(mouseY)
        };
    }

    private static int nodeWidth(RecipeTreeNode node) {
        return node.recipe() == null ? LEAF_NODE_WIDTH : RECIPE_NODE_WIDTH;
    }

    private static boolean contains(double mouseX, double mouseY, int x, int y, int width, int height) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    private static boolean containsTreeArea(int mouseX, int mouseY, int x, int y, int width, int height) {
        return contains(mouseX, mouseY, x, y, width, height);
    }

    private record RenderCost(Cost cost, int x, int y, boolean leftover, String amountText, int amountColor) {
    }
}
