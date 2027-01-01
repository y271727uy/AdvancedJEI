package com.y271727uy.advancedjei.feature.recipetree.core.tree;

/** One expansion pass. The root is at depth zero and already occupies a slot. */
final class ExpansionBudget {
    final int maxDepth;
    final int maxNodes;
    private int used = 1;
    private boolean depthLimited;
    private boolean nodeLimited;

    ExpansionBudget(int maxDepth, int maxNodes) {
        this.maxDepth = maxDepth;
        this.maxNodes = maxNodes;
    }

    int used() { return used; }
    boolean depthLimited() { return depthLimited; }
    boolean nodeLimited() { return nodeLimited; }

    // Only check recipes that really can expand. Reaching a limit on a leaf is fine.
    boolean allows(int depth, int inputs) {
        if (inputs == 0) return true;
        if (depth >= maxDepth) {
            depthLimited = true;
            return false;
        }
        if (inputs > maxNodes - used) {
            nodeLimited = true;
            return false;
        }
        return true;
    }

    // Reserve all direct inputs before descending. A failed prototype reservation
    // just falls back to normal expansion and is not in itself a truncation.
    boolean reserve(int nodes) {
        if (nodes > maxNodes - used) return false;
        used += nodes;
        return true;
    }
}
