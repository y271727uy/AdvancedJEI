package com.y271727uy.advancedjei.feature.recipetree.ui;

import java.util.Random;

/** Run with Java 17, without a Minecraft client. */
public final class RecipeTreeViewportCheck {
    public static void main(String[] args) {
        var view = RecipeTreeViewport.of(320, 180, 1, 0, 0);
        if (view.node(-200, 0, 44, 22) || view.node(200, 0, 44, 22)
            || !view.intersects(-200, 0, 401, 1)) {
            throw new AssertionError("A crossing line must survive when both ends are off screen");
        }
        if (!view.node(184, 0, 44, 22) || !view.node(0, -103, 18, 22)) {
            throw new AssertionError("Partially visible decorations were clipped");
        }
        if (RecipeTreeViewport.of(160, 180, 1, 0, 0).node(120, 0, 18, 22)
            || !view.node(120, 0, 18, 22)) {
            throw new AssertionError("Panel width did not change the visible area");
        }

        Random random = new Random(7331);
        for (int i = 0; i < 100_000; i++) {
            int w = 120 + random.nextInt(880), h = 100 + random.nextInt(500);
            float zoom = 0.1f + random.nextFloat() * 2.4f;
            float dx = random.nextFloat() * 8000 - 4000, dy = random.nextFloat() * 1000 - 500;
            int x = random.nextInt(8000) - 4000, y = random.nextInt(1000) - 500;
            int rw = 1 + random.nextInt(450), rh = 1 + random.nextInt(40);
            double sx = w / 2.0 + ((double) x + dx) * zoom;
            double sy = h / 2.0 + ((double) y + dy) * zoom;
            boolean expected = sx < w && sy < h && sx + rw * (double) zoom > 0 && sy + rh * (double) zoom > 0;
            if (RecipeTreeViewport.of(w, h, zoom, dx, dy).intersects(x, y, rw, rh) != expected) {
                throw new AssertionError("Mismatch at case " + i);
            }
        }
        int visible = 0;
        for (int i = 0; i < 4096; i++) {
            if (view.node((i - 2048) * 28, 0, 18, 22)) visible++;
        }
        if (visible != 13) throw new AssertionError("Unexpected visible count " + visible);
        System.out.println("Viewport OK: 100000 transforms, " + visible + "/4096 icons in wide row");
    }
}
