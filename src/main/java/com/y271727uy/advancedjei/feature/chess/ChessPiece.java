package com.y271727uy.advancedjei.feature.chess;

public record ChessPiece(Type type, Color color) {
    public enum Color {
        WHITE,
        BLACK;

        public Color opposite() {
            return this == WHITE ? BLACK : WHITE;
        }
    }

    public enum Type {
        PAWN,
        ROOK,
        KNIGHT,
        BISHOP,
        QUEEN,
        KING
    }

    private static final ChessPiece[][] PIECES =
            new ChessPiece[Color.values().length][Type.values().length];

    static {
        for (Color color : Color.values())
            for (Type type : Type.values())
                PIECES[color.ordinal()][type.ordinal()] = new ChessPiece(type, color);
    }

    public static ChessPiece of(Type type, Color color) {
        return PIECES[color.ordinal()][type.ordinal()];
    }
}
