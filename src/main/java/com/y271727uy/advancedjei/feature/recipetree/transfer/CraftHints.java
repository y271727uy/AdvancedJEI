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

/** Postorder is part of the wire format: each producer must precede its consumer. */
final class CraftHints {
    private static final class Frame {
        final RecipeTreeNode node;
        final net.minecraft.resources.ResourceLocation id;
        final TreeMap<Integer, CraftNetwork.Hint> slots = new TreeMap<>();
        int next;

        Frame(RecipeTreeNode node, Recipe<?> recipe, boolean manual) {
            this.node = node;
            id = recipe.getId();
            for (var input : node.recipe().inputs()) {
                for (int index : input.slotIndexes()) slots.put(index, new CraftNetwork.Hint(-1, -1, manual));
            }
        }
    }

    private final java.util.ArrayDeque<Frame> stack = new java.util.ArrayDeque<>();
    private final List<CraftNetwork.Node> nodes = new ArrayList<>();
    private final boolean manual;
    private final Set<String> choices;
    private boolean accepted;

    CraftHints(RecipeTree tree) {
        manual = tree.manual();
        choices = tree.recipeChoices().keySet();
        enter(tree.root());
    }

    private boolean enter(RecipeTreeNode node) {
        if (stack.size() > 12 || node.recipe() == null || nodes.size() >= CraftNetwork.MAX_NODES) return false;
        Recipe<?> recipe = AutoCraftRegistry.unwrapRecipe(node.recipe().ref().recipe());
        if (recipe == null) return false;
        var frame = new Frame(node, recipe, manual);
        if (frame.slots.isEmpty() || frame.slots.size() > CraftNetwork.MAX_INPUTS) return false;
        stack.push(frame);
        return true;
    }

    private void link(Frame parent, RecipeTreeNode child, int producer) {
        int item = child.explicitChoice() ? Item.getId(child.stack().getItem()) : -1;
        var hint = new CraftNetwork.Hint(item, producer, manual || choices.contains(child.ingredientKey()));
        for (int index : child.inputSlotIndexes()) parent.slots.replace(index, hint);
    }

    // null means resume next frame. An empty list rejects a root that could not be encoded.
    List<CraftNetwork.Node> advance(long deadline) {
        int remaining = 128;
        while (!stack.isEmpty()) {
            if (remaining-- == 0 || System.nanoTime() >= deadline) return null;
            var frame = stack.peek();
            var children = frame.node.children();
            if (frame.next < children.size()) {
                var child = children.get(frame.next++);
                if (!enter(child)) link(frame, child, -1);
                continue;
            }
            stack.pop();
            int producer = -1;
            if (nodes.size() < CraftNetwork.MAX_NODES) {
                producer = nodes.size();
                nodes.add(new CraftNetwork.Node(frame.id, List.copyOf(frame.slots.values())));
            }
            if (stack.isEmpty()) accepted = producer >= 0;
            else link(stack.peek(), frame.node, producer);
        }
        return accepted ? List.copyOf(nodes) : List.of();
    }
}
