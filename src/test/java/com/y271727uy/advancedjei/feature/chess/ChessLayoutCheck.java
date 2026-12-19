package com.y271727uy.advancedjei.feature.chess;

import java.util.Set;
import mezz.jei.common.util.ImmutableRect2i;

public final class ChessLayoutCheck {
    public static void main(String[] args) {
        for (int width = 18; width <= 360; width += 3) {
            for (int height = 50; height <= 500; height += 5) {
                var area = new ImmutableRect2i(350, 8, width, height);
                var blocked = new ImmutableRect2i(350, 8, width, 20);
                var layout = ChessLayout.fit(area, Set.of(blocked));
                if (width < 72 || height < 125) {
                    if (layout != null) throw new AssertionError("Insufficient space");
                    continue;
                }
                if (layout == null || layout.left() < area.x()
                        || layout.left() + layout.size() * 8 > area.x() + width
                        || layout.top() - ChessLayout.HEADER < 28
                        || layout.top() + layout.size() * 8 + ChessLayout.FOOTER > area.y() + height) {
                    throw new AssertionError(area.toString());
                }
            }
        }
        System.out.println("Chess layout checks passed");
    }
}
