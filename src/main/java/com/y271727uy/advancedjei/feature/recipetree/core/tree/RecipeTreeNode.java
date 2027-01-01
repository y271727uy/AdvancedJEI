package com.y271727uy.advancedjei.feature.recipetree.core.tree;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.model.Progress;
import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.util.ToolWear;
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
    // Opened by hand although nothing below it has to be made.
    boolean showIdle;
    boolean cycle;
    RecipeTreeNode feedback;
    PlannerAmount amount = PlannerAmount.ONE;
    PlannerAmount crafts = PlannerAmount.ZERO;
    // What this input adds to the raw materials of the plan.
    PlannerAmount cost = PlannerAmount.ZERO;
    // A pass visits only inputs that still need work. Unvisited descendants
    // of a supplied node inherit completion without a recursive write/reset.
    static final class ProgressPass {
        private long generation;
        private Progress fallback = Progress.UNSTARTED;

        void begin(boolean inventory) {
            generation++;
            fallback = inventory ? Progress.COMPLETED : Progress.UNSTARTED;
        }
    }

    ProgressPass pass;
    private long lastVisit;
    private PlannerAmount remaining = PlannerAmount.ZERO;
    private Progress progress = Progress.UNSTARTED;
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
        this.alternatives = TreeStacks.copies(alternatives);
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

    public List<String> alternativeKeys() {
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

    /** Exact structural match for display sharing. Demand and stock belong to each path. */
    public boolean sameDisplayBranch(RecipeTreeNode other) {
        if (cycle || other.cycle || feedback != null || other.feedback != null
            || expanded != other.expanded
            || !ingredientKey.equals(other.ingredientKey)
            || (recipe == null) != (other.recipe == null)
            || (recipe != null && !recipe.ref().key().equals(other.recipe.ref().key()))
            || !ItemStack.isSameItemSameTags(stack, other.stack)
            || children.size() != other.children.size()) return false;
        boolean filtered = duplicatesTemplate();
        if (filtered != other.duplicatesTemplate()) return false;
        for (int i = 0; i < children.size(); i++) {
            var a = children.get(i);
            var b = other.children.get(i);
            if (filtered && a.amount.isZero() != b.amount.isZero()) return false;
            // The upstream slots may offer different substitutes for the same
            // selected tool. Inside the shared recipe all choices must match.
            if (a.explicitChoice != b.explicitChoice || !a.alternativeKeys().equals(b.alternativeKeys())
                || !a.inputSlotIndexes.equals(b.inputSlotIndexes) || !a.sameDisplayBranch(b)) return false;
        }
        return true;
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

    public void setShowIdle(boolean showIdle) {
        this.showIdle = showIdle;
    }

    /**
     * No input has to be made: another step already has the tool, or it is in stock. Materials in stock stay open to
     * show progress. They are used up, so folding them would move the canvas with every craft.
     */
    public boolean idle() {
        if (showIdle || recipe == null || children.isEmpty() || !remaining().isZero()) return false;
        if (toolCovered()) return true;
        for (var child : children) {
            if (!child.amount.isZero() || !child.remaining().isZero()) return false;
        }
        return true;
    }

    /** A tool which the stock saves from being made. Only craft mode completes a node, with all that lies below it. */
    public boolean toolCovered() {
        return recipe != null && progress() == Progress.COMPLETED && !"root".equals(path) && ToolWear.of(stack) != null;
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

    void recordProgress(PlannerAmount remaining, Progress progress) {
        this.lastVisit = pass.generation;
        this.remaining = remaining;
        this.progress = progress;
    }

    public PlannerAmount remaining() {
        return pass != null && lastVisit != pass.generation ? PlannerAmount.ZERO : remaining;
    }

    public Progress progress() {
        return pass != null && lastVisit != pass.generation ? pass.fallback : progress;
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
