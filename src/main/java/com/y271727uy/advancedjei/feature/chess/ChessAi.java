package com.y271727uy.advancedjei.feature.chess;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Three-ply negamax search with alpha-beta pruning. */
public final class ChessAi {
    private ChessAi() {}

    public static ChessMove choose(ChessBoard board, ChessPiece.Color color) {
        return choose(board, color, null);
    }

    static ChessMove choose(ChessBoard board, ChessPiece.Color color, AtomicBoolean cancelled) {
        ChessBoard work = board.copy();
        List<ChessMove> rootMoves = work.legalMoves(color);
        if (rootMoves.isEmpty()) return null;
        sortByCapture(work, rootMoves);
        ChessBoard.Undo[] undos = { new ChessBoard.Undo(), new ChessBoard.Undo(), new ChessBoard.Undo() };
        List<ChessMove> leafScratch = new ArrayList<>(16);
        ChessMove best = rootMoves.get(0);
        int score = -1_000_000;
        for (ChessMove move : rootMoves) {
            if (cancelled != null && cancelled.get()) return null;
            work.makeMove(move, undos[0]);
            int candidate = -search(work, color.opposite(), 2, -1_000_000, -score, undos, leafScratch, cancelled);
            work.unmakeMove(undos[0]);
            if (cancelled != null && cancelled.get()) return null;
            if (candidate > score) {
                best = move;
                score = candidate;
            }
        }
        return best;
    }

    private static int search(
            ChessBoard board,
            ChessPiece.Color side,
            int depth,
            int alpha,
            int beta,
            ChessBoard.Undo[] undos,
            List<ChessMove> leafScratch,
            AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) return 0;
        if (depth == 0) {
            if (!board.hasLegalMove(side)) return board.isChecked(side) ? -100_000 : 0;
            int score = board.countPseudoMoves(side, leafScratch);
            for (int i = 0; i < 64; i++) {
                ChessPiece piece = board.get(i);
                if (piece == null) continue;
                int center = 14 - Math.abs(7 - 2 * (i % 8)) - Math.abs(7 - 2 * (i / 8));
                int bonus = piece.type() == ChessPiece.Type.KING ? -center : center;
                score += (piece.color() == side ? 1 : -1) * (value(piece.type()) + bonus);
            }
            return score;
        }
        List<ChessMove> moves = board.legalMoves(side);
        if (moves.isEmpty()) return board.isChecked(side) ? -100_000 - depth : 0;
        sortByCapture(board, moves);
        ChessBoard.Undo undo = undos[depth];
        for (ChessMove move : moves) {
            if (cancelled != null && cancelled.get()) return 0;
            board.makeMove(move, undo);
            alpha = Math.max(alpha, -search(board, side.opposite(), depth - 1, -beta, -alpha, undos, leafScratch, cancelled));
            board.unmakeMove(undo);
            if (alpha >= beta) break;
        }
        return alpha;
    }

    private static void sortByCapture(ChessBoard board, List<ChessMove> moves) {
        if (moves.size() <= 1) return;
        moves.sort(Comparator.comparingInt(
                m -> board.get(m.end()) == null ? 0 : -value(board.get(m.end()).type())));
    }

    private static int value(ChessPiece.Type type) {
        return switch (type) {
            case PAWN -> 100;
            case KNIGHT, BISHOP -> 300;
            case ROOK -> 500;
            case QUEEN -> 900;
            case KING -> 0;
        };
    }
}
