package com.y271727uy.advancedjei.feature.recipetree.core.tree;

import com.y271727uy.advancedjei.feature.recipetree.core.model.RecipeSnapshot;
import com.y271727uy.advancedjei.feature.recipetree.core.util.ToolWear;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import mezz.jei.api.constants.RecipeTypes;
import net.minecraft.world.item.ItemStack;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Counts tools by the crafts they last for. All steps of a tree share them. Uses left in the last tool are kept for
 * the next step that wants the same one.
 */
public final class ToolUses {
    private static final class Pool {
        PlannerAmount uses = PlannerAmount.ZERO;
        PlannerAmount tools = PlannerAmount.ZERO;
    }

    private final Map<String, Pool> pools = new HashMap<>();

    /** The wear of an input which this recipe hands back, or null if it is a material. */
    public static ToolWear wear(RecipeSnapshot recipe, ItemStack input) {
        return RecipeTypes.CRAFTING.equals(recipe.ref().category().getRecipeType()) ? ToolWear.of(input) : null;
    }

    /** Fresh tools needed on their own for so many crafts with {@code each} of them in the grid. */
    public static PlannerAmount tools(ToolWear wear, ItemStack tool, int each, PlannerAmount crafts) {
        if (crafts.signum() <= 0) return PlannerAmount.ZERO;
        if (wear.endless()) return PlannerAmount.of(each);
        return crafts.multiply(each).ceilDiv(PlannerAmount.of(wear.uses(ToolWear.fresh(tool)))).max(PlannerAmount.of(each));
    }

    /**
     * More tools needed for these crafts than earlier steps leave over.
     *
     * @param stock called the first time a tool is asked for, to report every one there is
     */
    PlannerAmount take(ToolWear wear, RecipeTreeNode tool, PlannerAmount crafts, Consumer<Consumer<ItemStack>> stock) {
        if (crafts.signum() <= 0) return PlannerAmount.ZERO;
        var pool = pools.computeIfAbsent(tool.costGroupKey(), key -> {
            var found = new Pool();
            stock.accept(stack -> {
                var left = ToolWear.of(stack);
                if (left == null) return;
                found.uses = found.uses.add(PlannerAmount.of(left.uses(stack)).multiply(stack.getCount()));
                found.tools = found.tools.add(stack.getCount());
            });
            return found;
        });
        int each = tool.stack().getCount();
        if (wear.endless()) {
            var more = PlannerAmount.of(each).subtract(pool.tools).max(PlannerAmount.ZERO);
            pool.tools = pool.tools.add(more);
            return more;
        }
        var perTool = PlannerAmount.of(wear.uses(ToolWear.fresh(tool.stack())));
        var needed = crafts.multiply(each);
        var more = needed.subtract(pool.uses).max(PlannerAmount.ZERO).ceilDiv(perTool)
            .max(PlannerAmount.of(each).subtract(pool.tools));
        pool.tools = pool.tools.add(more);
        pool.uses = pool.uses.add(more.multiply(perTool)).subtract(needed);
        return more;
    }
}
