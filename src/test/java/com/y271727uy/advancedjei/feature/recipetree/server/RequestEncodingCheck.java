package com.y271727uy.advancedjei.feature.recipetree.server;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

public final class RequestEncodingCheck {
    private static void check(int count, int width) {
        var nodes = new ArrayList<CraftNetwork.Node>();
        for (int i = 0; i < count; i++) {
            var id = ResourceLocation.tryParse("sample:" + "x".repeat(width) + i);
            nodes.add(new CraftNetwork.Node(id, List.of(new CraftNetwork.Hint(-1, i - 1, i % 2 == 0),
                new CraftNetwork.Hint(98765, -1, false))));
        }
        var target = PlannerAmount.of(BigInteger.ONE.shiftLeft(230));
        var request = new CraftNetwork.Request(31, 400, target, nodes);
        var encoder = new CraftNetwork.Request.Encoder(request);
        if (encoder.advance(Long.MIN_VALUE) || encoder.result() != null) throw new AssertionError("expired slice");
        var expected = new FriendlyByteBuf(Unpooled.buffer());
        var actual = new FriendlyByteBuf(Unpooled.buffer());
        try {
            expected.writeInt(31).writeInt(400);
            expected.writeByteArray(target.toBigInteger().toByteArray());
            expected.writeCollection(nodes, (buf, node) -> node.encode(buf));
            int frames = 1;
            while (!encoder.advance(Long.MAX_VALUE)) {
                if (encoder.result() != null || ++frames > 20) throw new AssertionError("partial result");
            }
            if (expected.readableBytes() > 32000) {
                if (encoder.result() != null) throw new AssertionError("oversized request");
                return;
            }
            if (count > 32 && frames == 1) throw new AssertionError("quota ignored");
            if (encoder.result() == null) throw new AssertionError("rejected " + expected.readableBytes());
            encoder.result().encode(actual);
            if (!expected.equals(actual)) throw new AssertionError("wire bytes changed");
        } finally {
            actual.release();
            expected.release();
        }
    }

    public static void main(String[] args) {
        for (int count : new int[]{1, 31, 32, 33, 127, 128, 384}) {
            for (int width : new int[]{1, 8, 32, 50, 64, 128, 1024}) check(count, width);
        }
        for (int width = 31920; width <= 31960; width++) check(1, width);
        benchmark();
        System.out.println("Request byte compatibility, slice quota and packet bounds passed");
    }

    private static void benchmark() {
        var nodes = new ArrayList<CraftNetwork.Node>();
        for (int i = 0; i < 340; i++) {
            var id = ResourceLocation.tryParse("sample:recipe_" + "x".repeat(48) + i);
            nodes.add(new CraftNetwork.Node(id, List.of(
                new CraftNetwork.Hint(-1, i - 1, i % 2 == 0),
                new CraftNetwork.Hint(12345, -1, false),
                new CraftNetwork.Hint(67890, Math.max(-1, i - 2), true))));
        }
        var request = new CraftNetwork.Request(31, 400, PlannerAmount.of(1000000L), nodes);

        for (int w = 0; w < 20; w++) {
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try { request.encode(buf); } finally { buf.release(); }
            var enc = new CraftNetwork.Request.Encoder(request);
            while (!enc.advance(Long.MAX_VALUE)) {}
        }

        int runs = 50;
        long syncMax = 0, syncTotal = 0;
        int wireBytes = 0;
        for (int r = 0; r < runs; r++) {
            long t0 = System.nanoTime();
            // Old synchronous path: fitsPacket() encoded once, then Forge channel encoded again.
            var checkBuf = new FriendlyByteBuf(Unpooled.buffer());
            var sendBuf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                request.encode(checkBuf);
                wireBytes = checkBuf.readableBytes();
                request.encode(sendBuf);
            } finally {
                checkBuf.release();
                sendBuf.release();
            }
            long dt = System.nanoTime() - t0;
            syncTotal += dt;
            if (dt > syncMax) syncMax = dt;
        }

        long sliceMax = 0, sliceTotal = 0, sendCopyMax = 0;
        int sliceFrames = 0;
        for (int r = 0; r < runs; r++) {
            var enc = new CraftNetwork.Request.Encoder(request);
            int frames = 0;
            while (true) {
                long t0 = System.nanoTime();
                boolean done = enc.advance(t0 + 2_000_000L);
                long dt = System.nanoTime() - t0;
                sliceTotal += dt;
                if (dt > sliceMax) sliceMax = dt;
                frames++;
                if (done) break;
            }
            sliceFrames = frames;
            var sendBuf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                long t0 = System.nanoTime();
                enc.result().encode(sendBuf);
                long dt = System.nanoTime() - t0;
                if (dt > sendCopyMax) sendCopyMax = dt;
            } finally {
                sendBuf.release();
            }
        }

        System.out.printf("Packet encoding benchmark (%d nodes, %d bytes, avg over %d runs):%n",
            nodes.size(), wireBytes, runs);
        System.out.printf("  Sync (fitsPacket+send): avg=%6.3f ms, max single-frame=%6.3f ms (1 frame)%n",
            (syncTotal / (double) runs) / 1_000_000.0, syncMax / 1_000_000.0);
        System.out.printf("  Sliced Encoder        : avg=%6.3f ms, max slice=%6.3f ms (%d frames), final send copy max=%6.3f ms%n",
            (sliceTotal / (double) runs) / 1_000_000.0, sliceMax / 1_000_000.0, sliceFrames, sendCopyMax / 1_000_000.0);
    }
}
