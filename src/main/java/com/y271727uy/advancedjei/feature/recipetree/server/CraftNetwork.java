package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.advancedjei.api.autocraft.AutoCraftApi;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.advancedjei.AdvancedJEI;
import com.y271727uy.advancedjei.feature.recipetree.transfer.RecipeTreeTransfer;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;
import java.util.List;

public final class CraftNetwork {
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
        new ResourceLocation(AdvancedJEI.MODID, "craft"), () -> "6",
        NetworkRegistry.acceptMissingOr("6"), NetworkRegistry.acceptMissingOr("6"));

    public static final int MAX_QUEUE = 8;
    public static final int MAX_NODES = 384;
    public static final int MAX_INPUTS = AutoCraftApi.maxInputs();

    // A hint names an optional preferred item and an earlier candidate producer.
    // No client-supplied execution order, counts or machine slot numbers.
    public record Hint(int item, int producer, boolean fixed) {}
    public record Node(ResourceLocation recipe, List<Hint> inputs) {
        void encode(FriendlyByteBuf buf) {
            buf.writeResourceLocation(recipe);
            buf.writeCollection(inputs, (b, hint) -> b.writeVarInt(hint.item()).writeVarInt(hint.producer()).writeBoolean(hint.fixed()));
        }

        static Node decode(FriendlyByteBuf buf) {
            return new Node(buf.readResourceLocation(), buf.readCollection(
                FriendlyByteBuf.limitValue(java.util.ArrayList::new, MAX_INPUTS), b -> new Hint(b.readVarInt(), b.readVarInt(), b.readBoolean())));
        }
    }

    public record Request(int id, int menu, PlannerAmount target, List<Node> nodes) {
        public boolean fitsPacket() {
            var buffer = new FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
            try {
                encode(buffer);
                return buffer.readableBytes() <= 32000;
            } finally {
                buffer.release();
            }
        }

        void encode(FriendlyByteBuf buf) {
            buf.writeInt(id).writeInt(menu);
            buf.writeByteArray(target.toBigInteger().toByteArray());
            buf.writeCollection(nodes, (b, node) -> node.encode(b));
        }

        static Request decode(FriendlyByteBuf buf) {
            return new Request(buf.readInt(), buf.readInt(),
                PlannerAmount.of(new java.math.BigInteger(buf.readByteArray(TreeAmounts.MAX_BYTES))), buf.readCollection(
                FriendlyByteBuf.limitValue(java.util.ArrayList::new, MAX_NODES), Node::decode));
        }
    }
    public record Cancel(int id) {}
    public record Result(int id, long produced, CraftStop stop) {}

    public static void register() {
        CHANNEL.messageBuilder(Request.class, 0, NetworkDirection.PLAY_TO_SERVER)
            .encoder(Request::encode).decoder(Request::decode)
            .consumerMainThread((msg, ctx) -> CraftTasks.start(ctx.get().getSender(), msg)).add();
        CHANNEL.messageBuilder(Cancel.class, 1, NetworkDirection.PLAY_TO_SERVER)
            .encoder((msg, buf) -> buf.writeInt(msg.id())).decoder(buf -> new Cancel(buf.readInt()))
            .consumerMainThread((msg, ctx) -> CraftTasks.cancel(ctx.get().getSender(), msg.id())).add();
        CHANNEL.messageBuilder(Result.class, 2, NetworkDirection.PLAY_TO_CLIENT)
            .encoder((msg, buf) -> {
                buf.writeInt(msg.id()).writeLong(msg.produced());
                buf.writeEnum(msg.stop());
            })
            .decoder(buf -> new Result(buf.readInt(), buf.readLong(), buf.readEnum(CraftStop.class)))
            .consumerMainThread((msg, ctx) -> RecipeTreeTransfer.receive(msg)).add();
    }
}
