package com.y271727uy.advancedjei.feature.chess;

import mezz.jei.common.util.ImmutableRect2i;
import java.util.Set;

record ChessLayout(int left, int top, int size) {
    static final int HEADER = 18;
    static final int FOOTER = 15;

    // Try the top of the list and the first free row below each JEI exclusion.
    static ChessLayout fit(ImmutableRect2i area, Set<ImmutableRect2i> exclusions) {
        int max = Math.min(24, Math.min(area.width(), area.height() - HEADER - FOOTER) / 8);
        for (int size = max; size >= 9; size--) {
            int width = size * 8;
            int x = area.x() + (area.width() - width) / 2;
            int y = area.y();
            int height = width + HEADER + FOOTER;
            while (y + height <= area.y() + area.height()) {
                var bounds = new ImmutableRect2i(x, y, width, height);
                int next = y;
                for (var blocked : exclusions) {
                    if (bounds.intersects(blocked)) next = Math.max(next, blocked.y() + blocked.height());
                }
                if (next == y) return new ChessLayout(x, y + HEADER, size);
                y = next;
            }
        }
        return null;
    }

    boolean header(double x, double y) {
        return x >= left && x < left + size * 8 && y >= top - HEADER && y < top;
    }
}
