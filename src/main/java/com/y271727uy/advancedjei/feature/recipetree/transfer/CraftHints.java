package com.y271727uy.advancedjei.feature.recipetree.transfer;

import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTreeNode;
import com.y271727uy.advancedjei.feature.recipetree.server.AutoCraftRegistry;
import com.y271727uy.advancedjei.feature.recipetree.server.CraftNetwork;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Recipe;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import com.y271727uy.advancedjei.feature.recipetree.core.tree.RecipeTree;
import java.util.TreeMap;

final class CraftHints {
    static List<CraftNetwork.Node> collect(RecipeTree tree) {
        var nodes = new ArrayList<CraftNetwork.Node>();
        if (append(tree.root(), nodes, 0, tree.manual(), tree.recipeChoices().keySet()) < 0) return List.of();
        return nodes;
    }

    private static int append(RecipeTreeNode node, List<CraftNetwork.Node> nodes, int depth, boolean manual, Set<String> choices) {
        if (depth > 12 || node.recipe() == null || nodes.size() >= CraftNetwork.MAX_NODES) return -1;
        Recipe<?> recipe = AutoCraftRegistry.unwrapRecipe(node.recipe().ref().recipe());
        if (recipe == null) return -1;
        var slots = new TreeMap<Integer, CraftNetwork.Hint>();
        for (var input : node.recipe().inputs()) {
            for (int index : input.slotIndexes()) slots.put(index, new CraftNetwork.Hint(-1, -1, manual));
        }
        if (slots.isEmpty() || slots.size() > CraftNetwork.MAX_INPUTS) return -1;
        for (var child : node.children()) {
            int producer = append(child, nodes, depth + 1, manual, choices);
            int item = child.explicitChoice() ? Item.getId(child.stack().getItem()) : -1;
            for (int index : child.inputSlotIndexes()) slots.replace(index, new CraftNetwork.Hint(item, producer, manual || choices.contains(child.ingredientKey())));
        }
        if (nodes.size() >= CraftNetwork.MAX_NODES) return -1;
        nodes.add(new CraftNetwork.Node(recipe.getId(), List.copyOf(slots.values())));
        return nodes.size() - 1;
    }
}
