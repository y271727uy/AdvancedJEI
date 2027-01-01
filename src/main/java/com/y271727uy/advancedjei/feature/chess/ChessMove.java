package com.y271727uy.advancedjei.feature.chess;

/** Immutable move model adapted from EMI's chess implementation. */
public record ChessMove(int start, int end, int type) {
    private static final ChessMove[] CACHED = new ChessMove[64 * 64];

    public static ChessMove of(int start, int end, int type) {
        if (type != 0) return new ChessMove(start, end, type);
        int index = start + (end << 6);
        ChessMove move = CACHED[index];
        if (move == null) CACHED[index] = move = new ChessMove(start, end, 0);
        return move;
    }
}
