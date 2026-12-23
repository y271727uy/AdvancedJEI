package com.y271727uy.advancedjei.feature.recipetree.core.tree;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Progress;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.List;

public final class RecipeTreeNode {
    final ItemStack stack;
    final String ingredientKey;
    final RecipeSnapshot recipe;
    final List<ItemStack> alternatives;
    final String choiceKey;
    final String path;
    final List<Integer> inputSlotIndexes;
    final boolean explicitChoice;
    final List<RecipeTreeNode> children = new ArrayList<>();
    private String cachedCostGroupKey;
    private List<String> cachedAlternativeKeys;
    boolean expanded = true;
    boolean cycle;
    RecipeTreeNode feedback;
    PlannerAmount amount = PlannerAmount.ONE;
    PlannerAmount crafts = PlannerAmount.ZERO;
    PlannerAmount remaining = PlannerAmount.ZERO;
    Progress progress = Progress.UNSTARTED;
    int x;
    int y;

    RecipeTreeNode(ItemStack stack, RecipeSnapshot recipe) {
        this(stack, recipe, List.of(stack), "", "root", List.of(), false);
    }

    RecipeTreeNode(
        ItemStack stack,
        RecipeSnapshot recipe,
        List<ItemStack> alternatives,
        String choiceKey,
        String path,
        List<Integer> inputSlotIndexes,
        boolean explicitChoice
    ) {
        this.stack = TreeStacks.copyStack(stack);
        this.ingredientKey = IngredientKeys.ingredientKey(stack);
        this.recipe = recipe;
        this.alternatives = alternatives.stream().map(TreeStacks::copyStack).toList();
        this.choiceKey = choiceKey;
        this.path = path;
        this.inputSlotIndexes = List.copyOf(inputSlotIndexes);
        this.explicitChoice = explicitChoice;
    }

    public ItemStack stack() {
        return stack;
    }

    public String ingredientKey() {
        return ingredientKey;
    }

    public RecipeSnapshot recipe() {
        return recipe;
    }

    public List<ItemStack> alternatives() {
        return alternatives;
    }

    List<String> alternativeKeys() {
        List<String> keys = cachedAlternativeKeys;
        if (keys != null) {
            return keys;
        }
        if (alternatives.size() <= 1) {
            keys = List.of(ingredientKey);
        } else {
            List<String> built = new ArrayList<>(alternatives.size());
            for (ItemStack alt : alternatives) {
                built.add(IngredientKeys.ingredientKey(alt));
            }
            keys = List.copyOf(built);
        }
        cachedAlternativeKeys = keys;
        return keys;
    }

    String costGroupKey() {
        String key = cachedCostGroupKey;
        if (key != null) {
            return key;
        }
        if (explicitChoice || alternatives.size() <= 1) {
            key = ingredientKey;
        } else {
            List<String> raw = alternativeKeys();
            java.util.Set<String> distinct = new java.util.TreeSet<>(raw);
            key = distinct.isEmpty() ? ingredientKey : String.join("\u001F", distinct);
        }
        cachedCostGroupKey = key;
        return key;
    }

    public boolean hasAlternatives() {
        return alternatives.size() > 1;
    }

    public boolean isOutputChoice() {
        return recipe != null && "root".equals(path) && hasAlternatives();
    }

    public boolean explicitChoice() {
        return explicitChoice;
    }

    public List<Integer> inputSlotIndexes() {
        return inputSlotIndexes;
    }

    public List<RecipeTreeNode> children() {
        return children;
    }

    public boolean expanded() {
        return expanded;
    }

    public void setExpanded(boolean expanded) {
        this.expanded = expanded;
    }

    public boolean duplicatesTemplate() {
        return recipe != null && recipe.duplicatesTemplate(ingredientKey);
    }

    public boolean cycle() {
        return cycle;
    }

    RecipeTreeNode feedback() {
        return feedback;
    }

    void markCycle() {
        cycle = true;
    }

    public PlannerAmount amount() {
        return amount;
    }

    public PlannerAmount crafts() {
        return crafts;
    }

    public PlannerAmount remaining() {
        return remaining;
    }

    public Progress progress() {
        return progress;
    }

    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    public void setPosition(int x, int y) {
        this.x = x;
        this.y = y;
    }
}
