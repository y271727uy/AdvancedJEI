package com.y271727uy.advancedjei.feature.chess;

import com.y271727uy.advancedjei.AdvancedJEI;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.*;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.*;

@Mod.EventBusSubscriber(modid = AdvancedJEI.MODID)
public final class ChessNetwork {
    static final SimpleChannel CHANNEL =
            NetworkRegistry.newSimpleChannel(
                    new ResourceLocation(AdvancedJEI.MODID, "chess"),
                    () -> "1",
                    NetworkRegistry.acceptMissingOr("1"),
                    NetworkRegistry.acceptMissingOr("1"));

    enum Action {
        INVITE,
        ACCEPT,
        START_WHITE,
        START_BLACK,
        MOVE,
        END,
        FAILED,
        SENT
    }

    record Packet(Action action, String name, ChessMove move) {
        Packet(Action action, String name) {
            this(action, name, new ChessMove(0, 0, 0));
        }

        void encode(FriendlyByteBuf buf) {
            buf.writeEnum(action).writeUtf(name, 16);
            buf.writeByte(move.start()).writeByte(move.end()).writeByte(move.type());
        }

        static Packet decode(FriendlyByteBuf buf) {
            return new Packet(
                    buf.readEnum(Action.class),
                    buf.readUtf(16),
                    new ChessMove(buf.readByte(), buf.readByte(), buf.readByte()));
        }
    }

    public static void register() {
        CHANNEL.messageBuilder(Packet.class, 0)
                .encoder(Packet::encode)
                .decoder(Packet::decode)
                .consumerMainThread(
                        (packet, context) -> {
                            var ctx = context.get();
                            if (ctx.getDirection() == NetworkDirection.PLAY_TO_SERVER) {
                                if (ctx.getSender() != null) handle(ctx.getSender(), packet);
                            } else if (ctx.getDirection() == NetworkDirection.PLAY_TO_CLIENT) {
                                ChessOverlay.receive(packet);
                            }
                        })
                .add();
    }

    private static final class Game {
        final ServerPlayer white, black;
        final ChessBoard board = ChessBoard.initial();
        ChessPiece.Color turn = ChessPiece.Color.WHITE;

        Game(ServerPlayer white, ServerPlayer black) {
            this.white = white;
            this.black = black;
        }
    }

    private record Invitation(UUID from, long expires) {}

    private static final Map<UUID, Invitation> invitations = new HashMap<>();
    private static final Map<UUID, Game> games = new HashMap<>();
    private static final Map<UUID, Long> cooldown = new HashMap<>();
    private static final Map<UUID, Long> moveCooldown = new HashMap<>();

    private static void send(ServerPlayer player, Packet packet) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    private static void handle(ServerPlayer player, Packet packet) {
        UUID id = player.getUUID();
        Game game = games.get(id);
        if (game != null) {
            if (packet.action == Action.END) {
                finish(game, player);
            } else if (packet.action == Action.MOVE
                    && player == (game.turn == ChessPiece.Color.WHITE ? game.white : game.black)) {
                long now = player.serverLevel().getGameTime();
                if (now < moveCooldown.getOrDefault(id, 0L)) return;
                moveCooldown.put(id, now + 2);
                int start = packet.move.start();
                ChessPiece piece = game.board.get(start);
                if (piece == null || piece.color() != game.turn
                        || !game.board.legalMoves(start).contains(packet.move)) return;
                game.board.move(packet.move);
                game.turn = game.turn.opposite();
                send(game.white, packet);
                send(game.black, packet);
                if (!game.board.hasLegalMove(game.turn)) remove(game);
            }
            return;
        }
        if (packet.action != Action.INVITE && packet.action != Action.ACCEPT) return;
        long now = player.serverLevel().getGameTime();
        ServerPlayer other = player.getServer().getPlayerList().getPlayerByName(packet.name);
        String name = player.getGameProfile().getName();
        if (other != null
                && other != player
                && !games.containsKey(other.getUUID())
                && CHANNEL.isRemotePresent(other.connection.connection)) {
            UUID target = other.getUUID();
            if (packet.action == Action.INVITE && now >= cooldown.getOrDefault(id, 0L)) {
                cooldown.put(id, now + 60);
                invitations.values().removeIf(i -> i.from.equals(id));
                invitations.put(target, new Invitation(id, now + 1200));
                send(other, new Packet(Action.INVITE, name));
                send(player, new Packet(Action.SENT, packet.name));
                return;
            }
            Invitation invite = invitations.get(id);
            if (packet.action == Action.ACCEPT
                    && invite != null
                    && invite.from.equals(target)
                    && now < invite.expires) {
                invitations
                        .entrySet()
                        .removeIf(
                                e ->
                                        Set.of(id, target).contains(e.getKey())
                                                || Set.of(id, target).contains(e.getValue().from));
                Game match = new Game(other, player);
                games.put(id, match);
                games.put(target, match);
                send(other, new Packet(Action.START_WHITE, name));
                send(player, new Packet(Action.START_BLACK, other.getGameProfile().getName()));
                return;
            }
        }
        send(player, new Packet(Action.FAILED, packet.name));
    }

    private static void remove(Game game) {
        games.remove(game.white.getUUID());
        games.remove(game.black.getUUID());
    }

    private static void finish(Game game, ServerPlayer leaving) {
        remove(game);
        send(game.white == leaving ? game.black : game.white, new Packet(Action.END, ""));
    }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        UUID id = player.getUUID();
        invitations.remove(id);
        invitations.values().removeIf(i -> i.from.equals(id));
        cooldown.remove(id);
        moveCooldown.remove(id);
        Game game = games.get(id);
        if (game != null) finish(game, player);
    }

    @SubscribeEvent
    public static void stop(ServerStoppedEvent event) {
        games.clear();
        invitations.clear();
        cooldown.clear();
        moveCooldown.clear();
    }
}
