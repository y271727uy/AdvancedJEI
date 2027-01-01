package com.y271727uy.advancedjei.feature.recipetree.ui;

import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTreeCycleAnalysis;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTreeNode;
import com.y271727uy.advancedjei.feature.recipetree.integration.FluidRecipeIntegration;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

final class RecipeTreeCycleTooltip {
    private RecipeTreeCycleTooltip() {
    }

    static void drawSummary(GuiGraphics graphics, Font font, RecipeTree tree) {
        if (tree == null) return;
        List<RecipeTreeCycleAnalysis.Report> reports = tree.cycleReports();
        if (reports.isEmpty() && !tree.cycleAnalysisPending()) return;
        int detected = 0;
        for (RecipeTreeCycleAnalysis.Report report : reports) {
            if (!report.members().isEmpty()) detected++;
        }
        Component status = Component.translatable(tree.cycleAnalysisPending()
            ? "advancedjei.recipe_tree.cycle.pending"
            : cycleStatusKey(reports.get(0).status()));
        graphics.drawString(font,
            Component.translatable("advancedjei.recipe_tree.cycle.summary", detected, status),
            8, 8, 0xFF80D8FF, false);
    }

    static void render(
        GuiGraphics graphics,
        Font font,
        RecipeTree tree,
        RecipeTreeNode node,
        int mouseX,
        int mouseY
    ) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.translatable("advancedjei.recipe_tree.cycle.title"));
        if (tree == null) {
            lines.add(Component.translatable("advancedjei.recipe_tree.cycle.pending"));
        } else {
            var report = tree.cycleReport(node);
            if (tree.cycleAnalysisPending()) {
                lines.add(Component.translatable("advancedjei.recipe_tree.cycle.pending"));
            } else if (report == null) {
                lines.add(Component.translatable("advancedjei.recipe_tree.cycle.detected"));
            } else {
                String goal = report.goalKey();
                lines.add(Component.translatable("advancedjei.recipe_tree.cycle.status",
                    Component.translatable(cycleStatusKey(report.status())), cycleName(tree, goal),
                    cycleAmount(goal, report.goalAmount())));
                report.requiredSeed().forEach((key, amount) -> {
                    if (report.members().contains(key) && amount.signum() > 0) {
                        lines.add(Component.translatable("advancedjei.recipe_tree.cycle.seed",
                            cycleName(tree, key), cycleAmount(key, amount)));
                    }
                });
                var external = new java.util.LinkedHashMap<>(report.externalDemand());
                report.seedShortfall().forEach((key, amount) -> {
                    if (amount.signum() <= 0) return;
                    if (report.members().contains(key)) {
                        lines.add(Component.translatable("advancedjei.recipe_tree.cycle.shortfall",
                            cycleName(tree, key), cycleAmount(key, amount)));
                    } else {
                        external.merge(key, amount, java.math.BigInteger::max);
                    }
                });
                external.forEach((key, amount) -> {
                    if (amount.signum() > 0) lines.add(Component.translatable(
                        "advancedjei.recipe_tree.cycle.external", cycleName(tree, key), cycleAmount(key, amount)));
                });
                report.firings().forEach((recipe, amount) -> {
                    if (amount.signum() > 0) lines.add(Component.translatable(
                        "advancedjei.recipe_tree.cycle.firing",
                        cycleName(tree, report.recipeLabels().getOrDefault(recipe, goal)), amount.toString()));
                });
                for (com.y271727uy.computatio.api.cycle.CyclePlan.Run<String> run : report.runs()) {
                    if (run.repeatWidth() > 1 && run.repetitions().compareTo(java.math.BigInteger.ONE) > 0) {
                        lines.add(Component.translatable("advancedjei.recipe_tree.cycle.repeat",
                            run.repeatWidth(), run.repetitions().toString()));
                    }
                }
                if (tree.cycleStack(goal).getItem() instanceof net.minecraft.world.item.SmithingTemplateItem
                        && report.seedShortfall().containsKey(goal)) {
                    lines.add(Component.translatable("advancedjei.recipe_tree.cycle.first_template"));
                }
            }
        }
        graphics.renderTooltip(font, lines, Optional.empty(), mouseX, mouseY);
    }

    private static Component cycleName(RecipeTree tree, String key) {
        ItemStack stack = tree.cycleStack(key);
        if (stack.isEmpty()) return Component.translatable("advancedjei.recipe_tree.cycle.unknown");
        var fluid = FluidRecipeIntegration.treeFluid(stack);
        if (fluid.isPresent()) return fluid.get().getDisplayName();
        if (stack.getItem() instanceof net.minecraft.world.item.SmithingTemplateItem && !stack.hasCustomHoverName()) {
            if (stack.is(net.minecraft.world.item.Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE)) {
                return Component.translatable("advancedjei.recipe_tree.cycle.template", stack.getHoverName(),
                    Component.translatable("upgrade.minecraft.netherite_upgrade"));
            }
            var id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem());
            String pattern = id.getPath().replaceFirst("_armor_trim_smithing_template$", "");
            String translation = "trim_pattern." + id.getNamespace() + "." + pattern;
            if (net.minecraft.client.resources.language.I18n.exists(translation)) {
                return Component.translatable("advancedjei.recipe_tree.cycle.template", stack.getHoverName(),
                    Component.translatable(translation));
            }
        }
        return stack.getHoverName();
    }

    private static String cycleAmount(String key, Number amount) {
        return amount + (key.startsWith("fluid:") ? " mB" : "");
    }

    private static String cycleStatusKey(com.y271727uy.computatio.api.cycle.CycleStatus status) {
        return "advancedjei.recipe_tree.cycle.status." + status.name().toLowerCase(Locale.ROOT);
    }
}
