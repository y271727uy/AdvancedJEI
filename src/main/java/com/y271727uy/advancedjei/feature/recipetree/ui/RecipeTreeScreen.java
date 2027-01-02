package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.advancedjei.input.AdvancedKeys;
import com.mojang.blaze3d.platform.InputConstants;

import com.y271727uy.advancedjei.feature.recipetree.core.model.Analysis;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Progress;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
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
import mezz.jei.common.gui.JeiTooltip;
import mezz.jei.common.util.ImmutableRect2i;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** EMI-style viewer and crafting assistant for the active JEI recipe tree. */
public final class RecipeTreeScreen extends Screen {
    private static final int RECIPE_NODE_WIDTH = 44;
    private static final int LEAF_NODE_WIDTH = 18;
    private static final int NODE_HEIGHT = 22;
    /** The transfer marker uses the same 7x7 glyph as the candidate marker. */
    private static final int TRANSFER_BUTTON_SIZE = 7;
    private static final int HORIZONTAL_GAP = 10;
    private static final int Y_SPACING = 44;

    private static final int ASYNC_LAYOUT_THRESHOLD = 128;
    private static final long WAIT_NOTICE_NANOS = 200_000_000L;
    private final TreeTask<TreeShape.Result> layoutTask = new TreeTask<>();
    private final TreeTask<PlannerAmount> batchTask = new TreeTask<>();
    private RecipeTree activeTree;
    private final OutputChances outputChances = new OutputChances();
    private RecipeTreeNode layoutRoot;
    private boolean awaitingEdit;
    private boolean awaitingAnalysis;
    private boolean centerAfterEdit;
    private long waitNoticeSince;
    private RecipeTree.Opening opening;
    private final RecipeTreeStatsPanel stats = new RecipeTreeStatsPanel(outputChances);
    private final Screen parent;
    // In the order of the icons in recipe_tree_views.png.
    private enum View { TREE, LOCAL, REGION }
    private View view = View.REGION;
    private final TreeTask<RegionalMerge.Plan> regionTask = new TreeTask<>();
    private RegionInput cachedRegion;
    private RegionalMerge.Plan cachedPlan;
    private Component viewMessage;
    private long viewMessageUntil;

    public boolean openingTree() {
        return opening != null;
    }

    private boolean showWaitNotice() {
        long now = System.nanoTime();
        if (waitNoticeSince == 0L) waitNoticeSince = now;
        return now - waitNoticeSince >= WAIT_NOTICE_NANOS;
    }

    private boolean arranging() {
        return opening != null || awaitingEdit || (awaitingAnalysis && visibleNodes.isEmpty())
            || layoutTask.pending() || regionTask.pending();
    }
    private final Set<RecipeTreeNode> separated = new HashSet<>();
    private final IdleFolds<RecipeTreeNode> idleFolds = new IdleFolds<>();
    private RecipeTreeNode splitRoot;
    private static final int MERGE_RANGE = 3 * (RECIPE_NODE_WIDTH + HORIZONTAL_GAP);
    private final LocalTreeMerge<RecipeTreeNode> merge = new LocalTreeMerge<>();
    private final IdentityHashMap<RecipeTreeNode, String> sharedAmounts = new IdentityHashMap<>();
    private final List<RecipeTreeNode> visibleNodes = new ArrayList<>();
    private final List<Segment> connections = new ArrayList<>();
    private final List<RecipeTreeNode> drawnNodes = new ArrayList<>();
    private final List<Segment> drawnConnections = new ArrayList<>();
    private RecipeTreeViewport viewport;
    private float zoom = 1.0f;
    private float offsetX;
    private float offsetY;
    private boolean dragging;
    private int batchX;
    private int batchY;
    private int batchWidth;
    private static final int CHAIN_X = 30, STATS_X = CHAIN_X + 24, VIEW_X = STATS_X + 24,
        CANCEL_X = VIEW_X + 24;
    private ImmutableRect2i globalButtonArea = ImmutableRect2i.EMPTY;
    private int refreshTicks;
    private Analysis displayedAnalysis;
    private final InputChoicePopup inputChoice = new InputChoicePopup();
    private enum Removal { CLEAR_TREE, REMOVE_CHAIN }
    private Removal pendingAction;
    private RecipeTree pendingRemoval;
    private long confirmUntil;
    private boolean clearKeyHeld;

    private boolean confirmRemoval(RecipeTree tree, Removal action) {
        if (tree == null || !tree.craftingMode()) return true;
        long now = net.minecraft.Util.getMillis();
        if (pendingRemoval == tree && pendingAction == action && now < confirmUntil) {
            pendingRemoval = null;
            return true;
        }
        pendingAction = action;
        pendingRemoval = tree;
        confirmUntil = now + 3000;
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.translatable("advancedjei.chain.tree_confirm"), true);
        return false;
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if (InputConstants.getKey(keyCode, scanCode).equals(heldBranchKey)) heldBranchKey = null;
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
            RecipeTreeSession.advanceFrame();
            returnToTree();
            return;
        }
        RecipeTree.open(layout).ifPresent(job -> {
            job.foreground();
            var completed = job.advance();
            if (completed != null) {
                RecipeTreeSession.setGoal(completed);
                openCurrent(Minecraft.getInstance().screen);
                return;
            }
            var client = Minecraft.getInstance();
            var screen = new RecipeTreeScreen(client.screen);
            screen.opening = job;
            client.setScreen(screen);
        });
    }

    public static void openCurrent(Screen parent) {
        if (Config.RECIPE_TREE_ENABLED.get()) {
            RecipeTreeScreen screen = new RecipeTreeScreen(parent);
            Minecraft.getInstance().setScreen(screen);
        }
    }

    public static void returnToTree() {
        var client = Minecraft.getInstance();
        var previous = RecipeTreeSession.takeResolutionParent();
        if (previous instanceof RecipeTreeScreen tree) client.setScreen(tree);
        else openCurrent(client.screen);
    }

    /** The JEI/container screen underneath this tree, if one exists. */
    public Screen parentScreen() {
        return parent;
    }

    @Override
    protected void init() {
        RecipeTreeSession.cancelResolution();
        stats.resize(width, height);
        globalButtonArea = new ImmutableRect2i(6, height - 26, 20, 20);
        if (opening == null) rebuildLayout(true);
    }

    @Override
    public void tick() {
        if (!Config.RECIPE_TREE_ENABLED.get()) {
            onClose();
            return;
        }
        if (arranging()) return;
        RecipeTree tree = RecipeTreeSession.tree();
        if (tree != null && ++refreshTicks >= 10) {
            refreshTicks = 0;

            if (RecipeTreeSession.refreshLimits(tree)) {
                inputChoice.close();
                rebuildLayout(true);
                return;
            }
            tree.refreshCycleAnalysis();
            if (tree.craftingMode()) {
                Analysis analysis = RecipeTreeSession.analysis(tree);
                if (analysis != null && analysis != displayedAnalysis) {
                    // New stock can put a folded branch back to work.
                    if (view == View.REGION && updateIdleFolds(tree)) rebuildLayout(false);
                    else refreshStats(analysis);
                }
                RecipeTreeFavorites.refreshNow();
            }
        }
    }

    private void rebuildLayout(boolean recenter) {
        rebuildLayout(recenter, null);
    }

    private void clearLayoutState() {
        layoutTask.cancel();
        regionTask.cancel();
        batchTask.cancel();
        viewport = null;
        connections.clear();
        merge.clear();
        sharedAmounts.clear();
        visibleNodes.clear();
    }

    private void rebuildLayout(boolean recenter, RecipeTreeNode focus) {
        RecipeTree tree = RecipeTreeSession.tree();
        boolean keepDisplayed = tree != null && tree == activeTree && tree.root() == layoutRoot
            && !visibleNodes.isEmpty();
        if (activeTree != null && activeTree != tree) activeTree.cancelCycles(true);
        if (activeTree != tree) outputChances.clear();
        activeTree = tree;
        awaitingAnalysis = false;
        awaitingEdit = tree != null && RecipeTreeSession.refreshLimits(tree);
        if (awaitingEdit) {
            centerAfterEdit = recenter;
            if (!keepDisplayed) clearLayoutState();
            return;
        }
        if (tree == null) {
            clearLayoutState();
            layoutRoot = null;
            inputChoice.close();
            offsetX = 0;
            offsetY = 0;
            return;
        }

        Analysis analysis = tree.latestAnalysis();
        if (analysis == null && tree.advanceAnalysis(System.nanoTime() + 4_000_000L)) {
            analysis = tree.latestAnalysis();
        }
        if (analysis == null) analysis = RecipeTreeSession.analysis(tree);
        else if (!tree.analysisCurrent()) RecipeTreeSession.analysis(tree);
        if (analysis == null) {
            awaitingAnalysis = true;
            centerAfterEdit = recenter;
            if (!keepDisplayed) {
                clearLayoutState();
                layoutRoot = tree.root();
            }
            return;
        }
        final Analysis resolved = analysis;
        clearLayoutState();
        layoutRoot = tree.root();
        if (view == View.REGION) updateIdleFolds(tree);
        else idleFolds.clear();
        if (tree.nodeCount() >= ASYNC_LAYOUT_THRESHOLD) {
            var shape = TreeShape.capture(tree.root(), visibleNodes, this::visibleChildren,
                RecipeTreeScreen::nodeWidth);
            if (visibleNodes.size() >= ASYNC_LAYOUT_THRESHOLD) {
                var root = tree.root();
                layoutTask.start(net.minecraft.Util.backgroundExecutor(), Minecraft.getInstance(),
                    cancelled -> shape.layout(HORIZONTAL_GAP, Y_SPACING, cancelled), (result, error) -> {
                        if (RecipeTreeSession.tree() != tree || tree.root() != root) {
                            rebuildLayout(true);
                            return;
                        }
                        if (error != null) {
                            com.mojang.logging.LogUtils.getLogger().warn("Background tree layout failed", error);
                            layoutNow(tree);
                        } else {
                            for (int i = 0; i < visibleNodes.size(); i++) {
                                var point = result.positions().get(i);
                                visibleNodes.get(i).setPosition(point.x(), point.y());
                            }
                        }
                        finishLayout(tree, resolved, recenter, focus);
                    });
                return;
            }
        }
        layoutNow(tree);
        finishLayout(tree, resolved, recenter, focus);
    }

    private void layoutNow(RecipeTree tree) {
        visibleNodes.clear();
        RecipeTreeLayout.layout(tree.root(), this::visibleChildren,
            RecipeTreeScreen::nodeWidth, HORIZONTAL_GAP, Y_SPACING, (node, x, y, depth) -> {
                node.setPosition(x, y);
                visibleNodes.add(node);
            });
    }

    private void finishLayout(RecipeTree tree, Analysis analysis, boolean recenter, RecipeTreeNode focus) {
        // The planner and cycle solver always see the original, unmerged paths.
        tree.updateVisibleCycles(visibleNodes);
        if (splitRoot != tree.root()) {
            splitRoot = tree.root();
            separated.clear();
        }
        if (view != View.TREE) {
            merge.collect(tree.root(), MERGE_RANGE, RecipeTreeNode::x, this::visibleChildren,
                node -> node.recipe() != null && !node.cycle() && !separated.contains(node),
                RecipeTreeNode::sameDisplayBranch, (a, b) -> idleFolds.covers(a, b, this::visibleChildren));
            visibleNodes.removeIf(merge::hidden);
            for (var node : visibleNodes) {
                if (!merge.incoming(node)) continue;
                // Center between the copies drawn alike. Others leave no room below them, so stay above the inputs.
                int left = node.x(), right = left;
                for (var copy : merge.members(node)) {
                    if (!IdleFolds.sameShape(node, copy, this::visibleChildren)) continue;
                    left = Math.min(left, copy.x());
                    right = Math.max(right, copy.x());
                }
                shift(node, (left + right) / 2 - node.x());
            }
        }
        for (RecipeTreeNode node : visibleNodes) buildConnections(node);
        if (view == View.REGION && visibleNodes.size() > 2) {
            RegionInput input = captureRegion();
            if (input.equals(cachedRegion)) {
                applyRegion(cachedPlan);
            } else if (visibleNodes.size() >= ASYNC_LAYOUT_THRESHOLD) {
                var root = tree.root();
                regionTask.start(net.minecraft.Util.backgroundExecutor(), Minecraft.getInstance(), input::solve, (plan, error) -> {
                    if (RecipeTreeSession.tree() != tree || tree.root() != root) {
                        rebuildLayout(true);
                        return;
                    }
                    if (error == null) acceptRegion(input, plan);
                    else {
                        com.mojang.logging.LogUtils.getLogger().warn("Regional layout failed", error);
                        announceView("fallback");
                    }
                    completeLayout(tree, analysis, recenter, focus);
                });
                return;
            } else {
                acceptRegion(input, input.solve(() -> false));
            }
        }
        completeLayout(tree, analysis, recenter, focus);
    }

    private void cycleView() {
        separated.clear();
        view = View.values()[(view.ordinal() + 1) % View.values().length];
        announceView(view.name().toLowerCase(java.util.Locale.ROOT));
        rebuildLayout(true);
    }

    private static Component viewName(View view) {
        return Component.translatable("advancedjei.recipe_tree.view." + view.name().toLowerCase(java.util.Locale.ROOT));
    }

    private void announceView(String name) {
        viewMessage = Component.translatable("advancedjei.recipe_tree.view." + name);
        viewMessageUntil = net.minecraft.Util.getMillis() + 2200;
    }

    private record RegionInput(List<RegionalMerge.Node> nodes, List<RegionalMerge.Line> lines,
                               RegionalMerge.Settings settings) {
        RegionalMerge.Plan solve(java.util.function.BooleanSupplier cancelled) {
            return RegionalMerge.solve(nodes, lines, settings, cancelled,
                nodes.size() < ASYNC_LAYOUT_THRESHOLD ? 40_000 : 2_000_000);
        }
    }

    private RegionInput captureRegion() {
        var nodes = new ArrayList<RegionalMerge.Node>(visibleNodes.size());
        var lines = new ArrayList<RegionalMerge.Line>(connections.size());
        var indices = new IdentityHashMap<RecipeTreeNode, Integer>();
        int[] ancestors = new int[visibleNodes.size()];
        for (var node : visibleNodes) {
            int depth = node.y() / Y_SPACING;
            ancestors[depth] = nodes.size();
            indices.put(node, nodes.size());
            var copies = merge.members(node);
            nodes.add(new RegionalMerge.Node(depth == 0 ? -1 : ancestors[depth - 1],
                node.x(), node.y(), nodeWidth(node), node.ingredientKey(),
                node.recipe() == null ? null : node.recipe().ref().key(), node.expanded(),
                copies == null ? 1 : copies.size(), !node.cycle() && !separated.contains(node)));
        }
        for (var edge : connections) {
            lines.add(new RegionalMerge.Line(indices.get(edge.parent), edge.x, edge.y, edge.width, edge.height));
        }
        return new RegionInput(List.copyOf(nodes), List.copyOf(lines), new RegionalMerge.Settings(
            Config.REGION_DISTANCE.get() * (RECIPE_NODE_WIDTH + HORIZONTAL_GAP),
            Config.REGION_LEVELS.get() * Y_SPACING, Config.REGION_PARENTS.get()));
    }

    private void acceptRegion(RegionInput input, RegionalMerge.Plan plan) {
        if (plan.limited()) {
            announceView("fallback");
            return;
        }
        cachedRegion = input;
        cachedPlan = plan;
        applyRegion(plan);
    }

    private void applyRegion(RegionalMerge.Plan plan) {
        if (plan.links().isEmpty()) return;
        var added = new ArrayList<Segment>();
        Set<RecipeTreeNode> sources = new HashSet<>();
        for (var link : plan.links()) {
            var target = visibleNodes.get(link.target());
            var source = visibleNodes.get(link.source());
            // Runtime tags, pinned alternatives and folded descendants stay on the client thread.
            if (!target.sameDisplayBranch(source) || !IdleFolds.sameShape(target, source, this::visibleChildren)) continue;
            merge.join(target, source, this::visibleChildren);
            sources.add(source);
            for (var l : link.lines()) added.add(new Segment(target, l.x(), l.y(), l.width(), l.height()));
        }
        if (sources.isEmpty()) return;
        // Keep the incoming junction of a local group, discard its outgoing subtree.
        connections.removeIf(e -> merge.hidden(e.parent)
            && !(sources.contains(e.parent) && e.y < e.parent.y()));
        for (int i = 0; i < connections.size(); i++) {
            var e = connections.get(i);
            if (e.tip != null && sources.contains(e.tip)) {
                connections.set(i, new Segment(e.parent, e.x, e.y, e.width, e.height - RegionalMerge.TRIM));
            }
        }
        connections.addAll(added);
        visibleNodes.removeIf(merge::hidden);
    }

    private void completeLayout(RecipeTree tree, Analysis analysis, boolean recenter, RecipeTreeNode focus) {
        String batches = "x" + TreeAmounts.label(tree.batches());
        batchX = tree.root().x() + nodeWidth(tree.root()) / 2 + 6;
        batchY = tree.root().y() - 11;
        batchWidth = font.width(batches) + 12;
        refreshStats(analysis);
        if (recenter) fitViewToContent();
        if (focus != null) {
            var target = merge.representative(focus);
            if (visibleNodes.contains(target)) centerNode(target);
        }
    }

    // Exclude the clicked copies, their inputs and their ancestors. Other branches
    // can still share. Blocking ancestors prevents re-merging above the edit.
    private boolean separatePaths(RecipeTreeNode node, List<RecipeTreeNode> targets, boolean inside) {
        inside |= targets.contains(node);
        boolean affected = inside;
        for (var child : visibleChildren(node)) affected |= separatePaths(child, targets, inside);
        if (affected) separated.add(node);
        return affected;
    }

    private static boolean hasVisibleInputs(RecipeTreeNode node) {
        return node.duplicatesTemplate() ? node.children().stream().anyMatch(child -> child.amount().signum() > 0)
            : !node.children().isEmpty();
    }

    private boolean updateIdleFolds(RecipeTree tree) {
        return idleFolds.update(tree.root(), RecipeTreeNode::children, RecipeTreeNode::idle);
    }

    private void shift(RecipeTreeNode node, int dx) {
        if (dx == 0) return;
        node.setPosition(node.x() + dx, node.y());
        for (var child : visibleChildren(node)) shift(child, dx);
    }

    private boolean isOpen(RecipeTreeNode node) {
        return node.expanded() && !idleFolds.contains(node);
    }

    private void setOpen(RecipeTreeNode node, boolean open) {
        if (open) node.setExpanded(true);
        node.setShowIdle(open);
        // An idle branch folds by itself here, so leave the other views as they are.
        if (!open && !(view == View.REGION && node.idle())) node.setExpanded(false);
    }

    // Copies must stay alike to remain merged. Idle ones only open by themselves if no other copy shows the inputs.
    private void setOpen(List<RecipeTreeNode> copies, boolean open) {
        boolean idle = copies.stream().allMatch(copy -> idleFolds.contains(copy));
        if (open) {
            for (var copy : copies) {
                copy.setExpanded(true);
                copy.setShowIdle(idle);
            }
            return;
        }
        for (var copy : copies) copy.setShowIdle(false);
        if (view == View.REGION && copies.stream().allMatch(RecipeTreeNode::idle)) return;
        for (var copy : copies) copy.setExpanded(false);
    }

    private List<RecipeTreeNode> visibleChildren(RecipeTreeNode node) {
        if (!isOpen(node) || !hasVisibleInputs(node)) {
            return List.of();
        }
        if (!node.duplicatesTemplate()) {
            return node.children();
        }
        List<RecipeTreeNode> visible = new ArrayList<>(node.children().size());
        for (RecipeTreeNode child : node.children()) {
            if (child.amount().signum() > 0) {
                visible.add(child);
            }
        }
        return visible;
    }

    private void refreshStats(Analysis analysis) {
        displayedAnalysis = analysis;
        stats.refresh(RecipeTreeSession.tree(), analysis);
        if (view == View.TREE) return;
        for (var node : visibleNodes) {
            var members = merge.members(node);
            if (members == null) continue;
            PlannerAmount total = PlannerAmount.ZERO;
            for (var member : members) total = total.add(TreeStacks.mapAmount(member.stack(), member.amount()));
            sharedAmounts.put(node, FluidRecipeIntegration.treeFluid(node.stack()).isPresent()
                ? FluidRecipeIntegration.formatAmount(total) : RecipeTreeFormat.formatNodeAmount(node.stack(), total));
        }
    }

    private void fitViewToContent() {
        zoom = 1;
        offsetX = offsetY = 0;
        if (visibleNodes.isEmpty()) return;
        int left = batchX, right = batchX + batchWidth + 6;
        int top = batchY, bottom = batchY + 22;
        for (var entry : visibleNodes) {
            int radius = nodeWidth(entry) / 2;
            left = Math.min(left, entry.x() - radius);
            right = Math.max(right, entry.x() + radius);
            top = Math.min(top, entry.y() - NODE_HEIGHT / 2);
            bottom = Math.max(bottom, entry.y() + NODE_HEIGHT / 2);
        }
        float horizontal = Math.max(1, stats.canvasWidth() - 24) / (right - left + 40f);
        float vertical = Math.max(1, height - 48) / (bottom - top + 40f);
        zoom = Math.max(.1f, Math.min(zoom, Math.min(horizontal, vertical)));
        offsetX = -.5f * (left + right);
        offsetY = -.5f * (top + bottom);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xDD000000);
        if (opening != null) {
            if (opening.obsolete()) {
                onClose();
                return;
            }
            var completed = opening.advance();
            if (completed == null) {
                if (showWaitNotice()) {
                    graphics.drawCenteredString(font, branchText("exploring"), width / 2, height / 2, 0xFF92D6FF);
                }
                return;
            }
            opening = null;
            waitNoticeSince = 0L;
            RecipeTreeSession.setGoal(completed);
            rebuildLayout(true);
        }
        if (activeTree != RecipeTreeSession.tree()) {
            inputChoice.close();
            rebuildLayout(true);
        }
        if (activeTree != null && (awaitingEdit || activeTree.root() != layoutRoot
                || RecipeTreeSession.rebuilding(activeTree))) {
            if (!awaitingEdit || !RecipeTreeSession.rebuilding(activeTree)) {
                inputChoice.close();
                rebuildLayout(awaitingEdit && centerAfterEdit);
            }
            if (awaitingEdit) {
                if (showWaitNotice()) {
                    graphics.drawCenteredString(font, branchText("exploring"), width / 2, height / 2, 0xFF92D6FF);
                    return;
                }
                if (visibleNodes.isEmpty()) return;
            }
        }
        if (awaitingAnalysis) {
            if (activeTree != null && RecipeTreeSession.analysis(activeTree) != null) {
                rebuildLayout(centerAfterEdit);
            } else if (visibleNodes.isEmpty()) {
                return;
            }
        }
        if (!awaitingEdit && arranging()) {
            if (showWaitNotice()) {
                graphics.drawCenteredString(font, branchText("layout"), width / 2, height / 2, 0xFF92D6FF);
            }
            return;
        }
        if (!awaitingEdit) waitNoticeSince = 0L;
        RecipeTree tree = RecipeTreeSession.tree();
        int treeMouseX = treeMouseX(mouseX);
        int treeMouseY = treeMouseY(mouseY);
        if (tree != null) updateViewport();
        boolean overControls = tree != null && (stats.contains(mouseX, mouseY) || overStatsButton(tree, mouseX, mouseY)
            || overViewButton(tree, mouseX, mouseY) || overCancel(tree, mouseX, mouseY) || overChain(tree, mouseX, mouseY));
        RecipeTreeNode hovered = (tree == null || inputChoice.isOpen() || overControls)
            ? null
            : hoveredNodeAt(treeMouseX, treeMouseY);
        if (tree == null) {
            renderWelcome(graphics);
        } else {
            outputChances.beginFrame(hovered == null ? null : hovered.recipe());
            graphics.pose().pushPose();
            graphics.enableScissor(0, 0, stats.canvasWidth(), height);
            // Offsets are expressed in tree coordinates. Applying them after
            // scaling keeps fitting, dragging and hit testing in one system.
            graphics.pose().translate(stats.canvasWidth() / 2.0f, height / 2.0f, 0);
            graphics.pose().scale(zoom, zoom, 1.0f);
            graphics.pose().translate(offsetX, offsetY, 0);

            for (Segment line : drawnConnections) {
                graphics.fill(line.x, line.y, line.x + line.width, line.y + line.height,
                    RecipeTreeFormat.lineColor(displayProgress(line.parent), false));
            }
            for (RecipeTreeNode node : drawnNodes) {
                drawNode(graphics, node, node == hovered);
            }

            if (viewport.intersects(batchX, batchY, batchWidth + 6, 22)) {
                drawBatchLabel(graphics, tree, treeMouseX, treeMouseY);
            }
            graphics.pose().popPose();
            graphics.disableScissor();
        }

        RecipeTreeCycleTooltip.drawSummary(graphics, font, tree);
        if (tree != null) drawLimitWarning(graphics, tree);
        if (viewMessage != null && net.minecraft.Util.getMillis() < viewMessageUntil) {
            graphics.drawCenteredString(font, viewMessage, stats.canvasWidth() / 2, height - 42, 0xFF92D6FF);
        }
        if (tree != null) stats.render(graphics, font, inputChoice.isOpen() ? -1 : mouseX, mouseY);
        if (tree != null && !inputChoice.isOpen()) {
            boolean statsHover = overStatsButton(tree, mouseX, mouseY);
            RecipeTreeIcons.drawStatsButton(graphics, STATS_X, height - 26, statsHover, stats.isOpen());
            if (statsHover) {
                graphics.renderTooltip(font, Component.translatable("advancedjei.recipe_tree.stats.title"), mouseX, mouseY);
            }
            boolean viewHover = overViewButton(tree, mouseX, mouseY);
            RecipeTreeIcons.drawViewButton(graphics, VIEW_X, height - 26, viewHover, view.ordinal());
            if (viewHover) {
                graphics.renderTooltip(font, Component.translatable("advancedjei.recipe_tree.view.current", viewName(view)),
                    mouseX, mouseY);
            }
            boolean hover = overChain(tree, mouseX, mouseY);
            RecipeTreeIcons.drawChainButton(graphics, CHAIN_X, height - 26,
                hover && !stats.overMode(mouseX, mouseY), tree.craftingMode());
            if (hover) {
                String key = tree.craftingMode() ? "advancedjei.recipe_tree.mode.craft" : "advancedjei.recipe_tree.mode.view";
                if (pendingRemoval == tree && pendingAction == Removal.REMOVE_CHAIN
                    && tree.craftingMode() && net.minecraft.Util.getMillis() < confirmUntil) {
                    key = "advancedjei.chain.tree_confirm";
                }
                graphics.renderTooltip(font, font.split(Component.translatable(key), Math.min(245, width - 24)), mouseX, mouseY);
            }
        }
        if (canCancel(tree)) drawCancel(graphics, tree, mouseX, mouseY);
        drawHelp(graphics, mouseX, mouseY);
        if (inputChoice.isOpen()) {
            inputChoice.render(graphics, font, width, height, mouseX, mouseY);
        }
        RecipeTreeIcons.drawGlobalButton(graphics, globalButtonArea,
            isGlobalTreeButton(mouseX, mouseY), tree != null);
        if (!overControls) renderHoverTooltip(graphics, hovered, treeMouseX, treeMouseY, mouseX, mouseY);
    }

    private void drawLimitWarning(GuiGraphics graphics, RecipeTree tree) {
        int depth = tree.depthCutoff();
        int nodes = tree.nodeCutoff();
        if (depth == 0 && nodes == 0) return;
        int y = tree.cycleAnalysisPending() || !tree.cycleReports().isEmpty() ? 21 : 8;
        int available = Math.max(50, stats.canvasWidth() - 16);
        for (String reason : List.of("depth", "nodes")) {
            int limit = reason.equals("depth") ? depth : nodes;
            if (limit == 0) continue;
            var text = Component.translatable("advancedjei.recipe_tree.limit." + reason, limit);
            for (var line : font.split(text, available)) {
                graphics.drawString(font, line, 8, y, 0xFFFFB653);
                y += font.lineHeight + 2;
            }
        }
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

    private record Segment(RecipeTreeNode parent, int x, int y, int width, int height, RecipeTreeNode tip) {
        Segment(RecipeTreeNode parent, int x, int y, int width, int height) {
            this(parent, x, y, width, height, null);
        }
    }

    private Progress displayProgress(RecipeTreeNode node) {
        var members = merge.members(node);
        var state = node.progress();
        if (members != null) {
            for (int i = 1; i < members.size(); i++) {
                if (members.get(i).progress() != state) return Progress.PARTIAL;
            }
        }
        return state;
    }

    private int portX(RecipeTreeNode child) {
        return merge.port(child, child.x());
    }

    private void buildConnections(RecipeTreeNode parent) {
        List<RecipeTreeNode> children = visibleChildren(parent);
        if (children.isEmpty()) return;
        int y1 = parent.y() + NODE_HEIGHT / 2;
        int y2 = children.get(0).y() - NODE_HEIGHT / 2;
        int middle = (y1 + y2) / 2;
        // All siblings share the same stem and horizontal line. Keep each leg
        // independent: the horizontal line can cross the view with both ends outside.
        connections.add(new Segment(parent, parent.x(), y1, 1, middle - y1 + 1));
        int left = portX(children.get(0));
        int right = portX(children.get(children.size() - 1));
        connections.add(new Segment(parent, left, middle, right - left + 1, 1));
        for (RecipeTreeNode child : children) {
            // Keep each parent's original bus. Join only consecutive legs on a separate
            // lower track, so a shared input cannot short two unrelated sibling buses.
            int join = merge.incoming(child) ? (middle + y2) / 2 : y2;
            connections.add(new Segment(parent, portX(child), middle, 1, join - middle + 1, merge.incoming(child) ? null : child));
            if (merge.incoming(child) && !merge.hidden(child)) {
                var group = merge.members(child);
                int first = portX(child), last = first;
                for (var copy : group) {
                    first = Math.min(first, portX(copy));
                    last = Math.max(last, portX(copy));
                }
                connections.add(new Segment(child, first, join, last - first + 1, 1));
                connections.add(new Segment(child, child.x(), join, 1, y2 - join + 1, child));
            }
        }
    }

    private void updateViewport() {
        var next = RecipeTreeViewport.of(stats.canvasWidth(), height, zoom, offsetX, offsetY);
        if (next.equals(viewport)) return;
        viewport = next;
        drawnNodes.clear();
        drawnConnections.clear();
        for (var node : visibleNodes) {
            if (next.node(node.x(), node.y(), nodeWidth(node), NODE_HEIGHT)) drawnNodes.add(node);
        }
        for (var line : connections) {
            if (next.intersects(line.x, line.y, line.width, line.height)) drawnConnections.add(line);
        }
    }

    private List<Component> chances(RecipeTreeNode node) {
        if (node.recipe() == null) return List.of();
        var hints = outputChances.get(node.recipe());
        if (hints.isEmpty()) return List.of();
        var lines = new ArrayList<Component>(hints.size() + 1);
        lines.add(Component.translatable("advancedjei.recipe_tree.chance_notice")
            .withStyle(style -> style.withColor(OutputChances.ORANGE & 0xFFFFFF)));
        for (var hint : hints) lines.add(hint.line());
        return lines;
    }

    private void drawNode(GuiGraphics graphics, RecipeTreeNode node, boolean hovered) {
        int width = nodeWidth(node);
        int left = node.x() - width / 2;
        int top = node.y() - NODE_HEIGHT / 2;
        if (node.recipe() != null) {
            int border = node.cycle() ? 0xFFFF5555
                : !outputChances.get(node.recipe()).isEmpty() ? OutputChances.ORANGE : RecipeTreeFormat.lineColor(displayProgress(node), hovered);
            graphics.renderOutline(left, top, width, NODE_HEIGHT, border);
            IDrawable icon = RecipeTreeFavorites.categoryIcon(node.recipe().ref().category());
            if (icon != null) {
                icon.draw(graphics, left + 3, top + 3);
            } else {
                RecipeTreeIcons.drawCategoryFallback(graphics, left + 3, top + 3, border);
            }
        }

        if (node.recipe() == null && node.cycle()) {
            graphics.renderOutline(left, top, width, NODE_HEIGHT, 0xFFFF5555);
        }
        var members = merge.members(node);
        int outline = stats.outline(node);
        if (members != null) {
            for (var member : members) {
                int color = stats.outline(member);
                if (color != 0) outline = color;
                if (outline == 0xFFFFD35C) break;
            }
        }
        if (outline != 0) graphics.renderOutline(left - 2, top - 2, width + 4, NODE_HEIGHT + 4, outline);
        int itemX = itemLeft(node);
        int itemY = node.y() - 8;
        ItemStack stack = node.stack();
        if (!FluidRecipeIntegration.render(graphics, stack, itemX, itemY)) {
            graphics.renderItem(stack, itemX, itemY);
        }
        String amount = members == null ? RecipeTreeFormat.formatNodeAmount(stack, node.amount()) : sharedAmounts.get(node);
        drawAmount(graphics, amount, itemX, itemY, RecipeTreeFormat.amountColor(displayProgress(node)));
        if (members == null && node.hasAlternatives()) {
            drawAlternativeMarker(graphics, node, itemX, itemY);
        }
        if (members != null && node.recipe() != null) {
            // Block icons are 3D, so lift the branch count above them like the item amounts.
            graphics.pose().pushPose();
            graphics.pose().translate(0, 0, 300);
            graphics.drawString(font, "\u00D7" + members.size(), left + 2, top + 12, 0xFF92D6FF);
            graphics.pose().popPose();
        } else if (node.recipe() != null) {
            drawTransferButton(graphics, left, top);
        }

        if (node.recipe() != null && hasVisibleInputs(node)) {
            int markerColor = isOpen(node) ? 0xFFFFFFFF : 0xFF80A8FF;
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
    private void drawPlusMarker(GuiGraphics gui, int x, int y, int tint) {
        var pose = gui.pose();
        pose.pushPose();
        pose.translate(x, y, 400);
        gui.fill(0, 0, 7, 7, 0xE0202020);
        gui.fill(1, 3, 6, 4, tint);
        gui.fill(3, 1, 4, 6, tint);
        pose.popPose();
    }

    private void drawTransferButton(GuiGraphics gui, int left, int top) {
        int inset = 19 - TRANSFER_BUTTON_SIZE;
        drawPlusMarker(gui, left + inset, top + inset, 0xFF80A8FF);
    }

    private void drawBatchLabel(GuiGraphics graphics, RecipeTree tree, int treeMouseX, int treeMouseY) {
        int color = containsTreeArea(treeMouseX, treeMouseY, batchX, batchY, batchWidth, 22)
            ? 0xFF8099FF
            : 0xFFFFFFFF;
        graphics.drawString(font, "x" + TreeAmounts.label(tree.batches()), batchX + 6, batchY + 7, color, true);
    }

    private void drawAmount(GuiGraphics graphics, String text, int x, int y, int color) {
        if (!text.isEmpty()) RecipeTreeFavorites.AmountOverlay.draw(graphics, text, color, null, x, y);
    }

    private static Component branchText(String name) {
        return Component.translatable("advancedjei.recipe_tree.branches." + name);
    }

    private boolean overBottomButton(int left, double x, double y) {
        return x >= left && x < left + 20 && y >= height - 26 && y < height - 6;
    }

    private boolean overStatsButton(RecipeTree tree, double x, double y) {
        return tree != null && !inputChoice.isOpen() && overBottomButton(STATS_X, x, y);
    }

    private boolean overViewButton(RecipeTree tree, double x, double y) {
        return tree != null && !inputChoice.isOpen() && overBottomButton(VIEW_X, x, y);
    }

    private boolean overChain(RecipeTree tree, double x, double y) {
        return tree != null && !inputChoice.isOpen()
            && (overBottomButton(CHAIN_X, x, y) || stats.overMode(x, y));
    }

    private boolean canCancel(RecipeTree tree) {
        return tree != null && (batchTask.pending() || tree.cycleAnalysisPending());
    }

    private boolean overCancel(RecipeTree tree, double x, double y) {
        return !inputChoice.isOpen() && canCancel(tree) && overBottomButton(CANCEL_X, x, y);
    }

    private void drawCancel(GuiGraphics g, RecipeTree tree, int mx, int my) {
        boolean hovered = overCancel(tree, mx, my);
        RecipeTreeIcons.drawCancelButton(g, CANCEL_X, height - 26, hovered);
        if (hovered) {
            Component tooltip = branchText("cancel").copy().append("\n")
                .append(branchText("cancel_hint").copy().withStyle(net.minecraft.ChatFormatting.GRAY));
            g.renderTooltip(font, font.split(tooltip, Math.min(width - 24, 245)), mx, my);
        }
    }

    private void drawHelp(GuiGraphics gui, int x, int y) {
        boolean hot = contains(x, y, width - 18, height - 18, 16, 16);
        gui.drawCenteredString(font, "?", width - 10, height - 14, hot ? 0xFF8099FF : -1);
        if (!hot) return;
        var help = Component.translatable("advancedjei.recipe_tree.help",
            AdvancedKeys.FOLD_COMPLETE.getTranslatedKeyMessage(), AdvancedKeys.SHOW_MISSING.getTranslatedKeyMessage(),
            AdvancedKeys.EXPAND_ALL.getTranslatedKeyMessage(), AdvancedKeys.MERGE_LOCAL.getTranslatedKeyMessage(),
            AdvancedKeys.GROUP_FOLD.getTranslatedKeyMessage(), AdvancedKeys.GROUP_TREE.getTranslatedKeyMessage(),
            Minecraft.getInstance().options.keyInventory.getTranslatedKeyMessage(),
            AdvancedKeys.CLEAR.getTranslatedKeyMessage(), AdvancedKeys.CENTER.getTranslatedKeyMessage());
        gui.renderTooltip(font, font.split(help, Math.min(width - 30, 280)), x, y);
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
                stackTooltip(graphics, choice, mouseX, mouseY);
                graphics.pose().popPose();
            }
            return;
        }
        if (node != null) {
            var members = merge.members(node);
            if (members != null) {
                List<Component> lines = new ArrayList<>();
                lines.add(FluidRecipeIntegration.treeFluid(node.stack()).map(fluid -> fluid.getDisplayName())
                    .orElseGet(() -> node.stack().getHoverName()));
                lines.addAll(chances(node));
                lines.add(Component.translatable("advancedjei.recipe_tree.shared", members.size()));
                for (int i = 0; i < members.size(); i++) {
                    var member = members.get(i);
                    var amount = TreeStacks.mapAmount(member.stack(), member.amount());
                    String unit = FluidRecipeIntegration.treeFluid(member.stack()).isPresent() ? " mB" : "";
                    var line = Component.literal((i + 1) + "   " + TreeAmounts.full(amount) + unit);
                    lines.add(line.withStyle(line.getStyle().withColor(RecipeTreeFormat.amountColor(member.progress()) & 0xFFFFFF)));
                }
                lines.add(Component.translatable("advancedjei.recipe_tree.split_hint", AdvancedKeys.MERGE_LOCAL.getTranslatedKeyMessage()));
                graphics.renderTooltip(font, lines, Optional.empty(), mouseX, mouseY);
            } else if (isTransferArea(node, mouseX, mouseY)) {
                var transfer = Component.translatable("advancedjei.recipe_tree.transfer");
                graphics.renderTooltip(font, transfer, mouseX, mouseY);
            } else if (isAlternativeArea(node, mouseX, mouseY)) {
                String choice = node.isOutputChoice() ? "output_choice"
                    : node.explicitChoice() ? "input_choice.selected" : "input_choice";
                var hint = Component.translatable("advancedjei.recipe_tree." + choice, node.alternatives().size());
                graphics.renderTooltip(font, hint, mouseX, mouseY);
            } else if (node.cycle()) {
                RecipeTreeCycleTooltip.render(graphics, font, RecipeTreeSession.tree(), node, mouseX, mouseY);
            } else if (isCategoryArea(node, mouseX, mouseY) && node.recipe() != null) {
                var lines = new ArrayList<Component>();
                lines.add(node.recipe().ref().category().getTitle());
                lines.addAll(chances(node));
                graphics.renderTooltip(font, lines, Optional.empty(), mouseX, mouseY);
            } else if ((node.recipe() != null && !outputChances.get(node.recipe()).isEmpty())
                || ((hasUnfixedAlternatives(node) || node.isOutputChoice()) && isItemArea(node, mouseX, mouseY))) {
                renderNodeTooltip(graphics, node, mouseX, mouseY);
            } else {
                stackTooltip(graphics, node.stack(), mouseX, mouseY);
            }
            return;
        }
        RecipeTree tree = RecipeTreeSession.tree();
        if (tree != null && containsTreeArea(treeMouseX, treeMouseY, batchX, batchY, batchWidth, 22)) {
            graphics.renderTooltip(font, Component.translatable("advancedjei.recipe_tree.batch", TreeAmounts.full(tree.batches())), mouseX, mouseY);
        }
    }

    /** Render the same rich tag/candidate tooltip used by JEI recipe slots. */
    private void stackTooltip(GuiGraphics gui, ItemStack item, int x, int y) {
        if (!FluidRecipeIntegration.renderTooltip(gui, item, x, y)) gui.renderTooltip(font, item, x, y);
    }

    private void renderNodeTooltip(GuiGraphics gui, RecipeTreeNode entry, int x, int y) {
        var jei = DirectoryRecipePlugin.getJeiRuntime();
        var item = entry.stack();
        if (jei == null) {
            stackTooltip(gui, item, x, y);
            return;
        }
        var single = item.getCount() == 1 ? item : TreeStacks.copyWithCount(item, 1);
        var manager = jei.getIngredientManager();
        FluidRecipeIntegration.toTyped(manager, single).ifPresentOrElse(ingredient -> {
            var box = new JeiTooltip();
            JeiTooltipIntegration.addIngredientTooltip(box, manager, ingredient);
            box.addAll(chances(entry));
            if (hasUnfixedAlternatives(entry) || entry.isOutputChoice()) {
                JeiTooltipIntegration.addAlternatives(box, jei, entry.alternatives());
            }
            var pose = gui.pose();
            pose.pushPose();
            pose.translate(0, 0, 700);
            box.draw(gui, x, y);
            pose.popPose();
        }, () -> stackTooltip(gui, single, x, y));
    }

    private RecipeTreeNode hoveredNode(double mouseX, double mouseY) {
        updateViewport();
        return hoveredNodeAt(treeMouseX(mouseX), treeMouseY(mouseY));
    }

    private RecipeTreeNode hoveredNodeAt(int treeX, int treeY) {
        for (RecipeTreeNode node : drawnNodes) {
            int width = nodeWidth(node);
            if (containsTreeArea(treeX, treeY, node.x() - width / 2, node.y() - NODE_HEIGHT / 2, width, NODE_HEIGHT)) {
                return node;
            }
        }
        return null;
    }

    private static int itemLeft(RecipeTreeNode entry) {
        return entry.recipe() == null ? entry.x() - 8 : entry.x() - nodeWidth(entry) / 2 + 24;
    }

    private boolean hit(double x, double y, int left, int top, int size) {
        return containsTreeArea(treeMouseX(x), treeMouseY(y), left, top, size, size);
    }

    private boolean isCategoryArea(RecipeTreeNode entry, double x, double y) {
        return entry.recipe() != null && hit(x, y, itemLeft(entry) - 22, entry.y() - 9, 18);
    }

    private boolean isAlternativeArea(RecipeTreeNode entry, double x, double y) {
        return entry.hasAlternatives() && hit(x, y, itemLeft(entry) + 10, entry.y() - 10, 7);
    }

    private boolean isItemArea(RecipeTreeNode entry, double x, double y) {
        return hit(x, y, itemLeft(entry), entry.y() - 8, 16);
    }

    private boolean isTransferArea(RecipeTreeNode entry, double x, double y) {
        if (entry == null || entry.recipe() == null) return false;
        int inset = 19 - TRANSFER_BUTTON_SIZE;
        return hit(x, y, itemLeft(entry) - 24 + inset, entry.y() - NODE_HEIGHT / 2 + inset, TRANSFER_BUTTON_SIZE);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (arranging()) return true;
        RecipeTree current = RecipeTreeSession.tree();
        if (overStatsButton(current, mouseX, mouseY)) {
            if (button == 0) stats.toggle(() -> rebuildLayout(true));
            return true;
        }
        if (overViewButton(current, mouseX, mouseY)) {
            if (button == 0) cycleView();
            return true;
        }
        if (overChain(current, mouseX, mouseY)) {
            if (button == 0 && confirmRemoval(current, Removal.REMOVE_CHAIN)) {
                RecipeTreeSession.setCraftingMode(!current.craftingMode());
                rebuildLayout(false);
                RecipeTreeFavorites.refreshNow();
            }
            return true;
        }
        if (overCancel(current, mouseX, mouseY)) {
            if (button == 0) {
                batchTask.cancel();
                RecipeTreeSession.tree().cancelCycles(false);
            }
            return true;
        }
        if (!inputChoice.isOpen() && RecipeTreeSession.tree() != null
            && stats.click(mouseX, mouseY, button, () -> rebuildLayout(true), this::focusNode,
                stack -> chooseRecipe(stack, null))) return true;
        if (treeShortcut(InputConstants.Type.MOUSE.getOrCreate(button))) return true;
        // The full-screen tree owns its return/clear button independently of JEI overlays.
        if (isGlobalTreeButton(mouseX, mouseY)) {
            if (button == 1) {
                if (!confirmRemoval(RecipeTreeSession.tree(), Removal.CLEAR_TREE)) return true;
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
        if (tree != null && containsTreeArea(point[0], point[1], batchX, batchY, batchWidth, 22)) {
            var root = tree.root();
            var snapshot = tree.prepareIdealBatch();
            batchTask.start(net.minecraft.Util.backgroundExecutor(), Minecraft.getInstance(), snapshot::solve,
                (amount, error) -> {
                    if (tree != RecipeTreeSession.tree() || tree.root() != root) return;
                    if (error != null) {
                        com.mojang.logging.LogUtils.getLogger().warn("Unable to calculate ideal batches", error);
                        return;
                    }
                    tree.setBatches(amount);
                    RecipeTreeSession.savePersistentState();
                    rebuildLayout(false);
                    RecipeTreeFavorites.refreshNow();
                });
            return true;
        }

        var target = hoveredNode(mouseX, mouseY);
        if (target != null && clickNode(tree, target, mouseX, mouseY, button)) return true;
        if (button != 0 && button != 2) return super.mouseClicked(mouseX, mouseY, button);
        dragging = true;
        return true;
    }

    private boolean clickNode(RecipeTree tree, RecipeTreeNode target, double x, double y, int button) {
        var group = merge.members(target);
        boolean shift = hasShiftDown();
        if (group == null) {
            if (button == 0 && isTransferArea(target, x, y)) {
                tree.directTransferStep(target).ifPresent(step -> RecipeTreeTransfer.transfer(step, false, shift));
                if (Minecraft.getInstance().screen == this) onClose();
                return true;
            }
            if (isAlternativeArea(target, x, y)) {
                if (button == 0) chooseInput(target);
                if (button == 1) {
                    RecipeTreeSession.clearInputSelection(target);
                    rebuildLayout(false);
                }
                return true;
            }
        }
        if (button == 1) {
            if (shift) RecipeTreeSession.clearResolution(target);
            else if (target.children().isEmpty()) return true;
            else if (group == null) setOpen(target, !isOpen(target));
            else setOpen(group, !isOpen(target));
            rebuildLayout(false);
            return true;
        }
        if (button != 0) return group != null;

        if (shift && group != null) {
            separatePaths(tree.root(), group, false);
            rebuildLayout(false, target);
        } else if (isCategoryArea(target, x, y)) {
            showExactRecipe(target);
        } else if (shift) {
            if (RecipeTreeSession.autoResolve(target)) rebuildLayout(false);
        } else if (isItemArea(target, x, y) && (group == null
            ? hasUnfixedAlternatives(target) && !target.isOutputChoice()
            : group.stream().allMatch(entry -> hasUnfixedAlternatives(entry)
                && entry.alternativeKeys().equals(target.alternativeKeys())))) {
            showCandidateDirectory(target);
        } else {
            var recipe = target.recipe();
            chooseRecipe(target.stack(), recipe == null ? null : recipe.ref().key());
        }
        return true;
    }

    private boolean isGlobalTreeButton(double x, double y) {
        return contains(x, y, 6, height - 26, 20, 20);
    }

    private void chooseInput(RecipeTreeNode node) {
        inputChoice.open(node);
    }

    private boolean hasUnfixedAlternatives(RecipeTreeNode node) {
        return node != null && node.hasAlternatives() && !node.explicitChoice();
    }

    private void showCandidateDirectory(RecipeTreeNode entry) {
        var jei = DirectoryRecipePlugin.getJeiRuntime();
        if (jei == null || entry == null) return;
        var manager = jei.getIngredientManager();
        var choices = entry.alternatives().stream().map(item -> TreeStacks.copyWithCount(item, 1))
            .map(item -> FluidRecipeIntegration.toTyped(manager, item)).flatMap(Optional::stream).toList();
        DirectoryViewer.show(jei.getRecipesGui(), choices);
    }

    private void chooseRecipe(ItemStack item, String previous) {
        var jei = DirectoryRecipePlugin.getJeiRuntime();
        if (jei == null || item.isEmpty()) return;
        IFocus<?> target = FluidRecipeIntegration.createOutputFocus(jei, item).orElse(null);
        if (target == null) target = RecipeLookup.createOutputFocus(jei, item).orElse(null);
        if (target == null) return;
        RecipeTreeSession.beginResolution(item, previous, this);
        jei.getRecipesGui().show(List.of(target));
        var client = Minecraft.getInstance();
        if (client.screen != this) return;
        RecipeTreeSession.cancelResolution();
        if (client.player != null) {
            var message = Component.translatable("advancedjei.recipe_browser.no_recipe");
            client.player.displayClientMessage(message, true);
        }
    }

    @SuppressWarnings("unchecked")
    private void showExactRecipe(RecipeTreeNode entry) {
        var jei = DirectoryRecipePlugin.getJeiRuntime();
        if (entry.recipe() == null || jei == null) return;
        var ref = entry.recipe().ref();
        var category = (mezz.jei.api.recipe.category.IRecipeCategory<Object>) ref.category();
        jei.getRecipesGui().showRecipes(category, List.of(ref.recipe()), List.of());
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (AdvancedKeys.CLEAR.matchesMouse(button)) clearKeyHeld = false;
        dragging = false;
        stats.release();
        return inputChoice.isOpen() || super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (inputChoice.isOpen() || stats.drag(y)) return true;
        if (!dragging || (button != 0 && button != 2)) return super.mouseDragged(x, y, button, dx, dy);
        offsetX += (float) (dx / zoom);
        offsetY += (float) (dy / zoom);
        return true;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        if (arranging()) return true;
        if (inputChoice.isOpen() && delta != 0) {
            inputChoice.scroll(delta < 0 ? 1 : -1);
            return true;
        }
        var active = RecipeTreeSession.tree();
        if (overStatsButton(active, x, y) || overViewButton(active, x, y)
            || overChain(active, x, y) || overCancel(active, x, y)) return true;
        if (active != null && stats.scroll(x, y, delta)) return true;
        if (delta == 0) return super.mouseScrolled(x, y, delta);
        if (active != null && containsTreeArea(treeMouseX(x), treeMouseY(y), batchX, batchY, batchWidth, 22)) {
            changeBatches(active, delta > 0);
        } else {
            zoomAt(x, y, delta > 0 ? .1f : -.1f);
        }
        return true;
    }

    private void changeBatches(RecipeTree active, boolean increase) {
        var current = active.batches();
        PlannerAmount next;
        if (hasControlDown()) {
            next = increase ? current.multiply(2) : current.ceilDiv(PlannerAmount.of(2));
        } else {
            int stride = hasShiftDown() ? 16 : 1;
            next = current.add(increase ? stride : -stride);
        }
        active.setBatches(next);
        RecipeTreeSession.savePersistentState();
        rebuildLayout(false);
        RecipeTreeFavorites.refreshNow();
    }

    private void zoomAt(double x, double y, float step) {
        float next = Math.min(2.5f, Math.max(.1f, zoom + step));
        if (next == zoom) return;
        offsetX = anchoredOffset(x - stats.canvasWidth() * .5, offsetX, next);
        offsetY = anchoredOffset(y - height * .5, offsetY, next);
        zoom = next;
    }

    private float anchoredOffset(double distance, float offset, float next) {
        float anchor = (float) (distance / zoom - offset);
        return (float) (distance / next - anchor);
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

    private InputConstants.Key heldBranchKey;

    private boolean treeShortcut(InputConstants.Key key) {
        if (opening != null || awaitingEdit || (awaitingAnalysis && visibleNodes.isEmpty())) return true;
        if (key.equals(heldBranchKey)) return true;
        RecipeTree tree = RecipeTreeSession.tree();
        if (tree != null && !inputChoice.isOpen() && !arranging()) {
            if (AdvancedKeys.MERGE_LOCAL.pressed(key) && !AdvancedKeys.typing(this)) {
                if (key.getType() != InputConstants.Type.MOUSE) heldBranchKey = key;
                cycleView();
                return true;
            }
            RecipeTree.BranchAction action = null;
            if (AdvancedKeys.FOLD_COMPLETE.pressed(key)) action = RecipeTree.BranchAction.FOLD_COMPLETE;
            else if (AdvancedKeys.SHOW_MISSING.pressed(key)) action = RecipeTree.BranchAction.SHOW_MISSING;
            else if (AdvancedKeys.EXPAND_ALL.pressed(key)) action = RecipeTree.BranchAction.EXPAND_ALL;
            if (action != null && !AdvancedKeys.typing(this)) {
                if (key.getType() != InputConstants.Type.MOUSE) heldBranchKey = key;
                tree.changeBranches(action);
                rebuildLayout(true);
                return true;
            }
        }
        if (AdvancedKeys.CENTER.pressed(key)) {
            rebuildLayout(true);
            return true;
        }
        if (AdvancedKeys.CLEAR.pressed(key)) {
            if (clearKeyHeld) return true;
            clearKeyHeld = true;
            if (!confirmRemoval(RecipeTreeSession.tree(), Removal.CLEAR_TREE)) return true;
            RecipeTreeSession.clear();
            onClose();
            return true;
        }
        return false;
    }

    @Override
    public void removed() {
        layoutTask.cancel();
        regionTask.cancel();
        batchTask.cancel();
        if (activeTree != null) activeTree.cancelCycles(true);
        super.removed();
    }

    @Override
    public void onClose() {
        RecipeTreeSession.cancelResolution();
        if (awaitingEdit) RecipeTreeSession.cancelEditor(activeTree);
        if (opening == null) RecipeTreeSession.restoreCraftingTree();
        if (parent == null) super.onClose();
        else Minecraft.getInstance().setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void focusNode(RecipeTreeNode target) {
        target = merge.representative(target);
        if (!visibleNodes.contains(target)) {
            if (expandPath(RecipeTreeSession.tree().root(), target)) rebuildLayout(false, target);
            return;
        }
        centerNode(target);
    }

    private void centerNode(RecipeTreeNode target) {
        zoom = Math.max(1.0f, zoom);
        offsetX = -target.x();
        offsetY = -target.y();
    }

    private static boolean expandPath(RecipeTreeNode node, RecipeTreeNode target) {
        if (node == target) return true;
        for (var child : node.children()) {
            if (expandPath(child, target)) {
                node.setExpanded(true);
                node.setShowIdle(true);
                return true;
            }
        }
        return false;
    }

    private int treeMouseX(double mouseX) {
        return (int) ((mouseX - stats.canvasWidth() / 2.0) / zoom - offsetX);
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


}
