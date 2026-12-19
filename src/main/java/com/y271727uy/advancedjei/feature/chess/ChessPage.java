package com.y271727uy.advancedjei.feature.chess;

import com.y271727uy.advancedjei.input.AdvancedKeys;

import static com.y271727uy.advancedjei.feature.chess.ChessNetwork.*;
import static com.y271727uy.advancedjei.feature.chess.ChessPiece.Color.*;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

final class ChessPage {
    private static final ResourceLocation PIECES =
            new ResourceLocation("advancedjei", "textures/gui/pieces.png");
    private final ChessBoard board = ChessBoard.initial();
    private ChessPiece.Color turn = WHITE;
    ChessPiece.Color side = WHITE;
    String opponent = "";
    boolean dragging;
    private int selected = -1;
    private List<ChessMove> moves = List.of(), promotion = List.of();
    private long moveMask;
    private int left, top, size;
    private CompletableFuture<ChessMove> reply;
    private AtomicBoolean aiCancelled;
    private boolean over, waiting;
    private boolean inCheck;
    private int checkedKing = -1;

    boolean online() {
        return !opponent.isEmpty();
    }

    void cancelAi() {
        if (aiCancelled != null) {
            aiCancelled.set(true);
            aiCancelled = null;
        }
        if (reply != null) {
            reply.cancel(false);
            reply = null;
        }
    }

    private static Component label(String key, Object... args) {
        return Component.translatable("advancedjei.chess." + key, args);
    }

    void play(ChessMove move) {
        if (move == null) return;
        board.move(move);
        turn = turn.opposite();
        waiting = false;
        clear();
        inCheck = board.isChecked(turn);
        checkedKing = inCheck ? board.kingSquare(turn) : -1;
        over = !board.hasLegalMove(turn);
        if (!over && !online() && turn == BLACK) {
            cancelAi();
            ChessBoard copy = board.copy();
            AtomicBoolean token = new AtomicBoolean();
            aiCancelled = token;
            reply = CompletableFuture.supplyAsync(() -> ChessAi.choose(copy, BLACK, token));
        }
    }

    private void submit(ChessMove move) {
        if (online()) {
            clear();
            waiting = true;
            CHANNEL.sendToServer(new Packet(Action.MOVE, "", move));
        } else play(move);
    }

    private void clear() {
        dragging = false;
        selected = -1;
        moves = promotion = List.of();
        moveMask = 0L;
    }

    private int orient(int square) {
        return side == WHITE ? square : 63 - square;
    }

    boolean contains(double x, double y) {
        return x >= left && x < left + size * 8 && y >= top && y < top + size * 8;
    }

    private int square(double x, double y) {
        return orient((int) (x - left) / size + 8 * ((int) (y - top) / size));
    }

    void press(double x, double y, int button) {
        if (button != 0) {
            clear();
            return;
        }
        if (over || waiting || turn != side) return;
        int at = square(x, y);
        if (!promotion.isEmpty()) {
            int choice = orient(at) - 26;
            if (choice >= 0 && choice < 4) submit(promotion.get(choice));
            return;
        }
        if (destination(at)) return;
        clear();
        if (board.get(at) != null
                && (board.get(at).color() == side
                        || (!online() && board.lastMove() == null && at >= 8 && at < 16))) {
            selected = at;
            if (board.get(at).color() == side) {
                moves = board.legalMoves(at);
                long mask = 0L;
                for (ChessMove m : moves) mask |= 1L << m.end();
                moveMask = mask;
            }
            dragging = true;
        }
    }

    void release(double x, double y) {
        dragging = false;
        if (!contains(x, y)) {
            clear();
            return;
        }
        int at = square(x, y);
        if (!online() && board.lastMove() == null && at == 4 && selected >= 8 && selected < 16) {
            ChessOverlay.invite();
            clear();
        } else destination(at);
    }

    private boolean destination(int at) {
        var choices = moves.stream().filter(m -> m.end() == at).toList();
        if (choices.isEmpty()) return false;
        if (choices.size() == 1) submit(choices.get(0));
        else promotion = choices;
        return true;
    }

    void render(GuiGraphics g, ChessLayout layout, int mx, int my, String invitation) {
        if (reply != null && reply.isDone()) {
            ChessMove move = reply.join();
            reply = null;
            play(move);
        }
        var font = Minecraft.getInstance().font;
        size = layout.size();
        left = layout.left();
        top = layout.top();
        int center = left + size * 4, bottom = top + size * 8;
        boolean hover = layout.header(mx, my);
        Component title = online() ? Component.literal(opponent) : label("title");
        g.drawCenteredString(font, "<", left + 5, top - 13, hover ? 0xFFFF99 : 0xFFFFFF);
        g.drawCenteredString(font, font.plainSubstrByWidth(title.getString(), size * 8 - 24),
                center, top - 13, hover ? 0xFFFF99 : 0xFFFFFF);
        boolean check = inCheck;
        int king = checkedKing;
        ChessMove last = board.lastMove();
        for (int i = 0; i < 64; i++) {
            int at = orient(i), x = left + i % 8 * size, y = top + i / 8 * size;
            int color = (i % 8 + i / 8) % 2 == 0 ? 0xFFE6D5B8 : 0xFF92745A;
            if (last != null && (at == last.start() || at == last.end())) color = 0xFFC6AC56;
            if (check && at == king) color = 0xFFC05349;
            if (at == selected) color = 0xFF91AB56;
            if ((moveMask & (1L << at)) != 0L) color = 0xFF73A98A;
            g.fill(x, y, x + size, y + size, color);
            if (board.get(at) != null && (!dragging || at != selected))
                draw(g, board.get(at), x, y);
        }
        if (dragging) draw(g, board.get(selected),
                Math.max(left, Math.min(left + 7 * size, mx - size / 2)),
                Math.max(top, Math.min(top + 7 * size, my - size / 2)));
        Component status = label("turn", label(turn == WHITE ? "white" : "black"));
        if (over)
            status =
                    check
                            ? label("checkmate", label(turn == WHITE ? "black" : "white"))
                            : label("stalemate");
        if (!online() && !invitation.isEmpty()) status = label("accept", AdvancedKeys.ACCEPT.getTranslatedKeyMessage(), invitation);
        if (!promotion.isEmpty()) status = label("promote");
        g.drawCenteredString(font, font.plainSubstrByWidth(status.getString(), size * 8), center, bottom + 3, 0xFFFFDD);
        if (!promotion.isEmpty()) {
            int x = left + size * 2, y = top + size * 3;
            g.fill(x - 4, y - 4, x + size * 4 + 4, y + size + 4, 0xFF414352);

            for (int i = 0; i < 4; i++)
                draw(
                        g,
                        ChessPiece.of(ChessBoard.promotion(promotion.get(i).type()), side),
                        x + i * size,
                        y);
        }
    }

    private void draw(GuiGraphics g, ChessPiece piece, int x, int y) {
        g.blit(
                PIECES,
                x,
                y,
                size,
                size,
                piece.type().ordinal() * 16,
                piece.color() == BLACK ? 0 : 16,
                16,
                16,
                256,
                256);
    }
}

