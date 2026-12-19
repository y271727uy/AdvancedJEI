package com.y271727uy.advancedjei.feature.recipetree.core.model;

import com.y271727uy.advancedjei.feature.recipetree.core.util.IngredientKeys;
import com.y271727uy.advancedjei.feature.recipetree.core.util.RecipeTreeOutputChoices;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class RecipeSnapshot {
    private final RecipeRef ref;
    private final List<RecipeInput> inputs;
    private final int inputSlotCount;
    private final boolean unsupportedInputs;
    private final List<ItemStack> outputs;
    private final List<List<ItemStack>> outputSlots;
    private final List<List<CycleMaterial>> cycleInputs;
    private final List<List<CycleMaterial>> cycleOutputs;
    private final String cycleUnsupportedReason;
    private final Set<String> outputKeys;
    private final List<ItemStack> singleSlotOutputs;
    private final Map<String, Long> singleSlotOutputAmounts;

    public RecipeSnapshot(
        RecipeRef ref,
        List<RecipeInput> inputs,
        int inputSlotCount,
        boolean unsupportedInputs,
        List<ItemStack> outputs,
        List<List<ItemStack>> outputSlots,
        List<List<CycleMaterial>> cycleInputs,
        List<List<CycleMaterial>> cycleOutputs,
        String cycleUnsupportedReason
    ) {
        this.ref = ref;
        this.inputs = List.copyOf(inputs);
        this.inputSlotCount = inputSlotCount;
        this.unsupportedInputs = unsupportedInputs;
        this.outputs = List.copyOf(outputs);
        List<List<ItemStack>> copiedOutputSlots = new ArrayList<>(outputSlots.size());
        boolean allSingleChoice = true;
        for (List<ItemStack> slot : outputSlots) {
            List<ItemStack> copy = List.copyOf(slot);
            copiedOutputSlots.add(copy);
            if (copy.size() > 1) {
                allSingleChoice = false;
            }
        }
        this.outputSlots = List.copyOf(copiedOutputSlots);
        this.cycleInputs = copyNested(cycleInputs);
        this.cycleOutputs = copyNested(cycleOutputs);
        this.cycleUnsupportedReason = cycleUnsupportedReason == null ? "" : cycleUnsupportedReason;

        Set<String> keys = new HashSet<>(Math.max(4, this.outputs.size() * 2));
        for (ItemStack output : this.outputs) {
            keys.add(IngredientKeys.ingredientKey(output));
        }
        this.outputKeys = Set.copyOf(keys);

        if (allSingleChoice) {
            List<ItemStack> fixedOutputs = new ArrayList<>(this.outputSlots.size());
            Map<String, Long> fixedAmounts = new HashMap<>(Math.max(4, this.outputSlots.size() * 2));
            for (List<ItemStack> slot : this.outputSlots) {
                if (slot.isEmpty()) continue;
                ItemStack stack = slot.get(0);
                fixedOutputs.add(stack);
                String key = IngredientKeys.ingredientKey(stack);
                long add = Math.max(0L, stack.getCount());
                fixedAmounts.merge(key, add, (a, b) -> a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b);
            }
            this.singleSlotOutputs = List.copyOf(fixedOutputs);
            this.singleSlotOutputAmounts = Map.copyOf(fixedAmounts);
        } else {
            this.singleSlotOutputs = null;
            this.singleSlotOutputAmounts = null;
        }
    }

    private static List<List<CycleMaterial>> copyNested(List<List<CycleMaterial>> source) {
        if (source.isEmpty()) return List.of();
        List<List<CycleMaterial>> result = new ArrayList<>(source.size());
        for (List<CycleMaterial> entry : source) {
            result.add(List.copyOf(entry));
        }
        return List.copyOf(result);
    }

    public RecipeRef ref() { return ref; }
    public List<RecipeInput> inputs() { return inputs; }
    public int inputSlotCount() { return inputSlotCount; }
    public boolean unsupportedInputs() { return unsupportedInputs; }
    public List<ItemStack> outputs() { return outputs; }
    public List<List<ItemStack>> outputSlots() { return outputSlots; }
    public List<List<CycleMaterial>> cycleInputs() { return cycleInputs; }
    public List<List<CycleMaterial>> cycleOutputs() { return cycleOutputs; }
    public String cycleUnsupportedReason() { return cycleUnsupportedReason; }

    public List<ItemStack> outputsFor(String wanted) {
        if (singleSlotOutputs != null) {
            return singleSlotOutputs;
        }
        return RecipeTreeOutputChoices.select(outputSlots, wanted, IngredientKeys::ingredientKey);
    }

    public boolean duplicatesTemplate(String key) {
        if (!simpleTemplateOutput(key) || unsupportedInputs || !cycleUnsupportedReason.isEmpty()) return false;
        int seeds = 0;
        for (var slot : cycleInputs) {
            boolean matches = false;
            for (var material : slot) {
                if (material.key().equals(key)) {
                    matches = true;
                    break;
                }
            }
            if (!matches) continue;
            if (slot.size() != 1 || slot.get(0).amount() != 1) return false;
            seeds++;
        }
        return seeds == 1;
    }

    private boolean simpleTemplateOutput(String key) {
        return cycleOutputs.size() == 1 && cycleOutputs.get(0).size() == 1
            && cycleOutputs.get(0).get(0).amount() == 2 && cycleOutputs.get(0).get(0).key().equals(key)
            && outputs.size() == 1 && outputs.get(0).getItem() instanceof net.minecraft.world.item.SmithingTemplateItem;
    }

    public boolean canExpand() {
        return !inputs.isEmpty();
    }

    public long outputAmount(String ingredientKey) {
        if (singleSlotOutputAmounts != null) {
            return Math.max(1L, singleSlotOutputAmounts.getOrDefault(ingredientKey, 0L));
        }
        return RecipeTreeOutputChoices.amount(outputSlots, ingredientKey, IngredientKeys::ingredientKey, ItemStack::getCount);
    }

    public boolean produces(String ingredientKey) {
        return outputKeys.contains(ingredientKey);
    }
}
