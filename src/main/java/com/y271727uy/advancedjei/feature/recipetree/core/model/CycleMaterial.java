package com.y271727uy.advancedjei.feature.recipetree.core.model;

public record CycleMaterial(String key, long amount) {
    public CycleMaterial {
        if (key == null || key.isBlank() || amount <= 0) {
            throw new IllegalArgumentException("Cycle material must have a key and positive amount");
        }
    }
}
