package com.y271727uy.advancedjei.feature.recipetree.ui;

/** Canvas bounds in tree coordinates. Round outwards to keep partial edge pixels. */
record RecipeTreeViewport(int left, int top, int right, int bottom) {
    static RecipeTreeViewport of(int width, int height, float zoom, float offsetX, float offsetY) {
        double halfWidth = width / (2.0 * zoom);
        double halfHeight = height / (2.0 * zoom);
        return new RecipeTreeViewport(
            (int) Math.floor(-halfWidth - offsetX), (int) Math.floor(-halfHeight - offsetY),
            (int) Math.ceil(halfWidth - offsetX), (int) Math.ceil(halfHeight - offsetY));
    }

    boolean intersects(int x, int y, int w, int h) {
        return x < right && x + w > left && y < bottom && y + h > top;
    }

    boolean node(int x, int y, int width, int height) {
        // Highlight outline, expansion marker and item decorations.
        return intersects(x - width / 2 - 3, y - height / 2 - 3, width + 6, height + 6);
    }
}
