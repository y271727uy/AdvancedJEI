package com.y271727uy.advancedjei.feature.recipetree.core.supply;

public final class CandidateSearchBudget {
    int remaining = CandidateSupply.MAX_CANDIDATE_SEARCH_VISITS;

    public boolean visit() {
        if (remaining <= 0) {
            return false;
        }
        remaining--;
        return true;
    }

    boolean exhausted() {
        return remaining <= 0;
    }
}
