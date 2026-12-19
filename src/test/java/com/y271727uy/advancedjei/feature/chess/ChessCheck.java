package com.y271727uy.advancedjei.feature.chess;

import static com.y271727uy.advancedjei.feature.chess.ChessPiece.Color.*;
import static com.y271727uy.advancedjei.feature.chess.ChessPiece.Type.*;

public final class ChessCheck {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static int perft(ChessBoard board, ChessPiece.Color turn, int depth) {
        var moves = board.legalMoves(turn);
        if (depth == 1) return moves.size();
        int count = 0;
        for (var move : moves) {
            var copy = board.copy();
            copy.move(move);
            count += perft(copy, turn.opposite(), depth - 1);
        }
        return count;
    }

    public static void main(String[] args) {
        var board = ChessBoard.initial();
        check(perft(board, WHITE, 4) == 197281);
        check(board.legalMoves(WHITE).contains(ChessAi.choose(board, WHITE)));
        for (int[] step : new int[][] {{53,45},{12,28},{54,38},{3,39}}) {
            var move = ChessMove.of(step[0], step[1], 0);
            check(board.legalMoves(step[0]).contains(move));
            board.move(move);
        }
        check(board.isCheckmate(WHITE));
        board = new ChessBoard();
        board.set(0, ChessPiece.of(KING, BLACK));
        board.set(18, ChessPiece.of(KING, WHITE));
        board.set(17, ChessPiece.of(QUEEN, WHITE));
        check(board.isStalemate(BLACK));
        board.set(17, null);
        board.set(14, ChessPiece.of(PAWN, WHITE));
        check(board.legalMoves(14).size() == 4);
        board = ChessBoard.initial();
        board.set(61, null);
        board.set(62, null);
        check(board.legalMoves(60).contains(ChessMove.of(60, 62, ChessBoard.CASTLE)));
        board.move(ChessMove.of(52, 36, 0));
        board.move(ChessMove.of(8, 16, 0));
        board.move(ChessMove.of(36, 28, 0));
        board.move(ChessMove.of(11, 27, 0));
        var capture = ChessMove.of(28, 19, ChessBoard.EN_PASSANT);
        check(board.legalMoves(28).contains(capture));
        board.move(capture);
        check(board.get(27) == null);
        System.out.println("Chess checks passed");
    }
}
