package com.y271727uy.advancedjei.feature.chess;

import java.util.ArrayList;
import java.util.List;

/** Local chess rules adapted from EMI's chess sidebar. Squares run from a8 (0) to h1 (63). */
public final class ChessBoard {
    public static final int EN_PASSANT = 1,
            CASTLE = 2,
            PROMOTE_QUEEN = 3,
            PROMOTE_KNIGHT = 4,
            PROMOTE_ROOK = 5,
            PROMOTE_BISHOP = 6;
    private static final int[] KNIGHT_OFFSETS = {
            1, 2, -1, 2, 1, -2, -1, -2, 2, 1, 2, -1, -2, 1, -2, -1
    };
    private ChessPiece[] pieces = new ChessPiece[64];
    private ChessMove lastMove;
    // bit 0/1 are black king/queen side, bit 2/3 are white king/queen side.
    private int castles;
    private int whiteKing = -1;
    private int blackKing = -1;

    static final class Undo {
        ChessMove move;
        ChessPiece moved;
        ChessPiece captured;
        int capturedSquare;
        int rookStart;
        int rookEnd;
        ChessMove prevLastMove;
        int prevCastles;
    }

    public ChessBoard copy() {
        ChessBoard copy = new ChessBoard();
        copy.pieces = pieces.clone();
        copy.lastMove = lastMove;
        copy.castles = castles;
        copy.whiteKing = whiteKing;
        copy.blackKing = blackKing;
        return copy;
    }

    public ChessPiece get(int x, int y) {
        return x < 0 || x >= 8 || y < 0 || y >= 8 ? null : get(x + y * 8);
    }

    public ChessPiece get(int square) {
        return square < 0 || square >= 64 ? null : pieces[square];
    }

    public void set(int x, int y, ChessPiece piece) {
        set(x + y * 8, piece);
    }

    public void set(int square, ChessPiece piece) {
        if (square < 0 || square >= 64) return;
        ChessPiece previous = pieces[square];
        if (previous != null && previous.type() == ChessPiece.Type.KING) {
            if (previous.color() == ChessPiece.Color.WHITE && whiteKing == square) whiteKing = -1;
            else if (previous.color() == ChessPiece.Color.BLACK && blackKing == square) blackKing = -1;
        }
        pieces[square] = piece;
        if (piece != null && piece.type() == ChessPiece.Type.KING) {
            if (piece.color() == ChessPiece.Color.WHITE) whiteKing = square;
            else blackKing = square;
        }
    }

    public ChessMove lastMove() {
        return lastMove;
    }

    public void move(ChessMove move) {
        makeMove(move, null);
    }

    void makeMove(ChessMove move, Undo undo) {
        ChessPiece piece = get(move.start());
        if (piece == null) return;
        int start = move.start();
        int end = move.end();
        ChessPiece captured = get(end);
        int capturedSquare = end;
        int rookStart = -1;
        int rookEnd = -1;
        if (undo != null) {
            undo.move = move;
            undo.moved = piece;
            undo.prevLastMove = lastMove;
            undo.prevCastles = castles;
            undo.rookStart = -1;
            undo.rookEnd = -1;
        }
        set(start, null);
        set(end, piece);
        if (move.type() == EN_PASSANT) {
            capturedSquare = end + (piece.color() == ChessPiece.Color.WHITE ? 8 : -8);
            captured = get(capturedSquare);
            set(capturedSquare, null);
        } else if (move.type() == CASTLE) {
            rookStart = end % 8 == 2 ? end - 2 : end + 1;
            rookEnd = end % 8 == 2 ? end + 1 : end - 1;
            set(rookEnd, get(rookStart));
            set(rookStart, null);
        } else if (move.type() >= PROMOTE_QUEEN) {
            set(end, ChessPiece.of(promotion(move.type()), piece.color()));
        }
        if (undo != null) {
            undo.captured = captured;
            undo.capturedSquare = capturedSquare;
            undo.rookStart = rookStart;
            undo.rookEnd = rookEnd;
        }
        revokeCastling(piece, start);
        if (captured != null && move.type() != EN_PASSANT) revokeCastling(captured, end);
        lastMove = move;
    }

    void unmakeMove(Undo undo) {
        if (undo == null || undo.moved == null) return;
        ChessMove move = undo.move;
        int start = move.start();
        int end = move.end();
        set(start, undo.moved);
        set(end, null);
        if (undo.captured != null) set(undo.capturedSquare, undo.captured);
        if (undo.rookStart >= 0) {
            set(undo.rookStart, get(undo.rookEnd));
            set(undo.rookEnd, null);
        }
        castles = undo.prevCastles;
        lastMove = undo.prevLastMove;
    }

    public int kingSquare(ChessPiece.Color color) {
        int king = color == ChessPiece.Color.WHITE ? whiteKing : blackKing;
        if (king >= 0) return king;
        for (int square = 0; square < 64; square++) {
            ChessPiece piece = pieces[square];
            if (piece != null && piece.color() == color && piece.type() == ChessPiece.Type.KING) {
                if (color == ChessPiece.Color.WHITE) whiteKing = square;
                else blackKing = square;
                return square;
            }
        }
        return -1;
    }

    public boolean isChecked(ChessPiece.Color color) {
        int king = kingSquare(color);
        return king < 0 || isSquareAttacked(king, color.opposite());
    }

    public boolean isCheckmate(ChessPiece.Color color) {
        return isChecked(color) && !hasLegalMove(color);
    }

    public boolean isStalemate(ChessPiece.Color color) {
        return !isChecked(color) && !hasLegalMove(color);
    }

    public boolean hasLegalMove(ChessPiece.Color color) {
        List<ChessMove> scratch = new ArrayList<>(16);
        Undo undo = new Undo();
        for (int square = 0; square < 64; square++) {
            ChessPiece piece = pieces[square];
            if (piece == null || piece.color() != color) continue;
            scratch.clear();
            addPseudoMoves(scratch, piece, square);
            for (int i = 0, n = scratch.size(); i < n; i++) {
                makeMove(scratch.get(i), undo);
                boolean ok = !isChecked(color);
                unmakeMove(undo);
                if (ok) return true;
            }
        }
        return false;
    }

    int countPseudoMoves(ChessPiece.Color color, List<ChessMove> scratch) {
        int count = 0;
        for (int square = 0; square < 64; square++) {
            ChessPiece piece = pieces[square];
            if (piece == null || piece.color() != color) continue;
            scratch.clear();
            addPseudoMoves(scratch, piece, square);
            count += scratch.size();
        }
        return count;
    }

    public List<ChessMove> legalMoves(ChessPiece.Color color) {
        List<ChessMove> moves = new ArrayList<>(32);
        List<ChessMove> scratch = new ArrayList<>(16);
        Undo undo = new Undo();
        for (int square = 0; square < 64; square++) {
            ChessPiece piece = pieces[square];
            if (piece == null || piece.color() != color) continue;
            scratch.clear();
            addPseudoMoves(scratch, piece, square);
            for (int i = 0, n = scratch.size(); i < n; i++) {
                ChessMove move = scratch.get(i);
                makeMove(move, undo);
                boolean ok = !isChecked(color);
                unmakeMove(undo);
                if (ok) moves.add(move);
            }
        }
        return moves;
    }

    public List<ChessMove> legalMoves(int square) {
        ChessPiece piece = get(square);
        if (piece == null) return List.of();
        List<ChessMove> pseudo = moves(square);
        if (pseudo.isEmpty()) return List.of();
        List<ChessMove> legal = new ArrayList<>(pseudo.size());
        Undo undo = new Undo();
        for (int i = 0, n = pseudo.size(); i < n; i++) {
            ChessMove move = pseudo.get(i);
            makeMove(move, undo);
            boolean ok = !isChecked(piece.color());
            unmakeMove(undo);
            if (ok) legal.add(move);
        }
        return legal;
    }

    /** Pseudo-legal moves, following EMI's move encoding. */
    public List<ChessMove> moves(int square) {
        ChessPiece self = get(square);
        if (self == null) return List.of();
        List<ChessMove> moves = new ArrayList<>();
        addPseudoMoves(moves, self, square);
        return moves;
    }

    private void addPseudoMoves(List<ChessMove> moves, ChessPiece self, int square) {
        int x = square % 8, y = square / 8;
        switch (self.type()) {
            case PAWN -> addPawnMoves(moves, self, square, x, y);
            case ROOK -> addRookMoves(moves, self, square, x, y);
            case KNIGHT -> {
                for (int i = 0; i < KNIGHT_OFFSETS.length; i += 2) {
                    addMove(moves, self, square, x + KNIGHT_OFFSETS[i], y + KNIGHT_OFFSETS[i + 1], 0);
                }
            }
            case BISHOP -> addBishopMoves(moves, self, square, x, y);
            case QUEEN -> {
                addRookMoves(moves, self, square, x, y);
                addBishopMoves(moves, self, square, x, y);
            }
            case KING -> addKingMoves(moves, self, square, x, y);
        }
    }

    private void addPawnMoves(List<ChessMove> moves, ChessPiece self, int square, int x, int y) {
        int direction = self.color() == ChessPiece.Color.BLACK ? 1 : -1,
                nextY = y + direction,
                promotion = nextY == 0 || nextY == 7 ? PROMOTE_QUEEN : 0;
        if (get(x, nextY) == null) {
            addMove(moves, self, square, x, nextY, promotion);
            if (y == (self.color() == ChessPiece.Color.BLACK ? 1 : 6)
                    && get(x, y + direction * 2) == null)
                addMove(moves, self, square, x, y + direction * 2, 0);
        }
        addPawnCapture(moves, self, square, x - 1, nextY, promotion);
        addPawnCapture(moves, self, square, x + 1, nextY, promotion);
        if (lastMove != null
                && Math.abs(lastMove.end() - lastMove.start()) == 16
                && lastMove.end() / 8 == y) {
            ChessPiece lastPiece = get(lastMove.end());
            if (lastPiece != null
                    && lastPiece.type() == ChessPiece.Type.PAWN
                    && lastPiece.color() != self.color()
                    && Math.abs(lastMove.end() % 8 - x) == 1)
                addMove(moves, self, square, lastMove.end() % 8, nextY, EN_PASSANT);
        }
    }

    private void addPawnCapture(
            List<ChessMove> moves, ChessPiece self, int square, int x, int y, int type) {
        ChessPiece target = get(x, y);
        if (target != null && target.color() != self.color())
            addMove(moves, self, square, x, y, type);
    }

    private void addKingMoves(List<ChessMove> moves, ChessPiece self, int square, int x, int y) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dy = -1; dy <= 1; dy++)
                if (dx != 0 || dy != 0) addMove(moves, self, square, x + dx, y + dy, 0);
        if (x != 4) return;
        int shift = self.color() == ChessPiece.Color.BLACK ? 0 : 2;
        if ((castles & (3 << shift)) == (3 << shift) || isChecked(self.color())) return;
        if ((castles & (2 << shift)) == 0
                && isPiece(0, y, ChessPiece.Type.ROOK, self.color())
                && get(1, y) == null
                && get(2, y) == null
                && get(3, y) == null
                && !isSquareAttacked(3 + y * 8, self.color().opposite()))
            addMove(moves, self, square, 2, y, CASTLE);
        if ((castles & (1 << shift)) == 0
                && isPiece(7, y, ChessPiece.Type.ROOK, self.color())
                && get(5, y) == null
                && get(6, y) == null
                && !isSquareAttacked(5 + y * 8, self.color().opposite()))
            addMove(moves, self, square, 6, y, CASTLE);
    }

    private boolean isSquareAttacked(int target, ChessPiece.Color attacker) {
        int x = target % 8,
                y = target / 8,
                pawnY = y + (attacker == ChessPiece.Color.WHITE ? 1 : -1);
        if (isPiece(x - 1, pawnY, ChessPiece.Type.PAWN, attacker)
                || isPiece(x + 1, pawnY, ChessPiece.Type.PAWN, attacker)) return true;
        for (int i = 0; i < KNIGHT_OFFSETS.length; i += 2)
            if (isPiece(x + KNIGHT_OFFSETS[i], y + KNIGHT_OFFSETS[i + 1], ChessPiece.Type.KNIGHT, attacker))
                return true;
        return attackedAlong(x, y, attacker, 1, 0, ChessPiece.Type.ROOK, ChessPiece.Type.QUEEN)
                || attackedAlong(x, y, attacker, -1, 0, ChessPiece.Type.ROOK, ChessPiece.Type.QUEEN)
                || attackedAlong(x, y, attacker, 0, 1, ChessPiece.Type.ROOK, ChessPiece.Type.QUEEN)
                || attackedAlong(x, y, attacker, 0, -1, ChessPiece.Type.ROOK, ChessPiece.Type.QUEEN)
                || attackedAlong(
                        x, y, attacker, 1, 1, ChessPiece.Type.BISHOP, ChessPiece.Type.QUEEN)
                || attackedAlong(
                        x, y, attacker, 1, -1, ChessPiece.Type.BISHOP, ChessPiece.Type.QUEEN)
                || attackedAlong(
                        x, y, attacker, -1, 1, ChessPiece.Type.BISHOP, ChessPiece.Type.QUEEN)
                || attackedAlong(
                        x, y, attacker, -1, -1, ChessPiece.Type.BISHOP, ChessPiece.Type.QUEEN)
                || isAdjacentKing(x, y, attacker);
    }

    private boolean attackedAlong(
            int x,
            int y,
            ChessPiece.Color attacker,
            int dx,
            int dy,
            ChessPiece.Type first,
            ChessPiece.Type second) {
        for (x += dx, y += dy; x >= 0 && x < 8 && y >= 0 && y < 8; x += dx, y += dy) {
            ChessPiece piece = get(x, y);
            if (piece == null) continue;
            return piece.color() == attacker && (piece.type() == first || piece.type() == second);
        }
        return false;
    }

    private boolean isAdjacentKing(int x, int y, ChessPiece.Color attacker) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dy = -1; dy <= 1; dy++)
                if ((dx != 0 || dy != 0) && isPiece(x + dx, y + dy, ChessPiece.Type.KING, attacker))
                    return true;
        return false;
    }

    private boolean isPiece(int x, int y, ChessPiece.Type type, ChessPiece.Color color) {
        ChessPiece piece = get(x, y);
        return piece != null && piece.type() == type && piece.color() == color;
    }

    private void addRookMoves(List<ChessMove> moves, ChessPiece self, int square, int x, int y) {
        addLine(moves, self, square, x, y, 1, 0);
        addLine(moves, self, square, x, y, -1, 0);
        addLine(moves, self, square, x, y, 0, 1);
        addLine(moves, self, square, x, y, 0, -1);
    }

    private void addBishopMoves(List<ChessMove> moves, ChessPiece self, int square, int x, int y) {
        addLine(moves, self, square, x, y, 1, 1);
        addLine(moves, self, square, x, y, 1, -1);
        addLine(moves, self, square, x, y, -1, 1);
        addLine(moves, self, square, x, y, -1, -1);
    }

    private void addLine(
            List<ChessMove> moves, ChessPiece self, int square, int x, int y, int dx, int dy) {
        for (x += dx, y += dy; x >= 0 && x < 8 && y >= 0 && y < 8; x += dx, y += dy) {
            ChessPiece target = get(x, y);
            if (target == null) addMove(moves, self, square, x, y, 0);
            else {
                if (target.color() != self.color() && target.type() != ChessPiece.Type.KING)
                    addMove(moves, self, square, x, y, 0);
                return;
            }
        }
    }

    private void addMove(
            List<ChessMove> moves, ChessPiece self, int start, int x, int y, int type) {
        if (x < 0 || x >= 8 || y < 0 || y >= 8) return;
        ChessPiece target = get(x, y);
        if (target != null
                && (target.color() == self.color() || target.type() == ChessPiece.Type.KING))
            return;
        moves.add(ChessMove.of(start, x + y * 8, type));
        if (type == PROMOTE_QUEEN) {
            moves.add(ChessMove.of(start, x + y * 8, PROMOTE_KNIGHT));
            moves.add(ChessMove.of(start, x + y * 8, PROMOTE_ROOK));
            moves.add(ChessMove.of(start, x + y * 8, PROMOTE_BISHOP));
        }
    }

    private void revokeCastling(ChessPiece piece, int square) {
        if (piece.type() == ChessPiece.Type.KING)
            castles |= piece.color() == ChessPiece.Color.BLACK ? 3 : 12;
        else if (piece.type() == ChessPiece.Type.ROOK) {
            if (square == 0) castles |= 2;
            else if (square == 7) castles |= 1;
            else if (square == 56) castles |= 8;
            else if (square == 63) castles |= 4;
        }
    }

    static ChessPiece.Type promotion(int type) {
        return switch (type) {
            case PROMOTE_KNIGHT -> ChessPiece.Type.KNIGHT;
            case PROMOTE_ROOK -> ChessPiece.Type.ROOK;
            case PROMOTE_BISHOP -> ChessPiece.Type.BISHOP;
            default -> ChessPiece.Type.QUEEN;
        };
    }

    public static ChessBoard initial() {
        ChessBoard board = new ChessBoard();
        ChessPiece.Type[] row = {
            ChessPiece.Type.ROOK,
            ChessPiece.Type.KNIGHT,
            ChessPiece.Type.BISHOP,
            ChessPiece.Type.QUEEN,
            ChessPiece.Type.KING,
            ChessPiece.Type.BISHOP,
            ChessPiece.Type.KNIGHT,
            ChessPiece.Type.ROOK
        };
        for (int x = 0; x < 8; x++) {
            board.set(x, 1, ChessPiece.of(ChessPiece.Type.PAWN, ChessPiece.Color.BLACK));
            board.set(x, 6, ChessPiece.of(ChessPiece.Type.PAWN, ChessPiece.Color.WHITE));
            board.set(x, 0, ChessPiece.of(row[x], ChessPiece.Color.BLACK));
            board.set(x, 7, ChessPiece.of(row[x], ChessPiece.Color.WHITE));
        }
        return board;
    }
}
