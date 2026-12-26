package io.github.chernegasergiy.versionbridge.waterdog;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.github.chernegasergiy.versionbridge.core.*;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.List;
import java.util.function.Consumer;
import org.cloudburstmc.protocol.bedrock.codec.v2259.Bedrock_v2259;
import org.cloudburstmc.protocol.bedrock.codec.v527.Bedrock_v527;
import org.cloudburstmc.protocol.bedrock.data.auth.AuthType;
import org.cloudburstmc.protocol.bedrock.data.auth.CertificateChainPayload;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionCodec;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayStatusPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestChunkRadiusPacket;
import org.cloudburstmc.protocol.common.util.VarInts;

/** A 1.19.0 client's Login must wait for the server to respond with NetworkSettings. */
public class HandshakeTest {
    public static void main(String[] args) {
        for (var version : dev.waterdog.waterdogpe.network.protocol.ProtocolVersion.values()) {
            int protocol = version.getProtocol();
            if (protocol >= 475 && protocol < 554) handshake(version.getCodec());
        }
        leakSafetyOnErrors();
    }

    static void leakSafetyOnErrors() {
        System.out.println("-- leakSafetyOnErrors");

        // 1. TranslationSession.read() throwing during tryEncode on an unbuffered packet
        var badPacket = new org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket();
        badPacket.setTransactionType(null);
        try (var session = new TranslationSession(Bedrock_v527.CODEC, Bedrock_v2259.CODEC, List.of(), ignored -> {})) {
            BedrockPacketWrapper wrapper = BedrockPacketWrapper.create(30, 0, 0, badPacket, null);
            try {
                List<BedrockPacketWrapper> out = session.clientbound(wrapper, ByteBufAllocator.DEFAULT);
                check("failed unbuffered encode dropped", out.isEmpty());
                out.forEach(BedrockPacketWrapper::release);
            } finally {
                wrapper.release();
            }
        }

        // 2. TranslationSession.translate() throwing RuntimeException on a ref-counted packet
        ByteBuf chunkBuf = ByteBufAllocator.DEFAULT.buffer();
        chunkBuf.writeBytes(new byte[]{0, 0, 0, 0});
        var chunk = new LevelChunkPacket();
        chunk.setData(chunkBuf);
        ProtocolStep throwingStep = new ProtocolStep() {
            @Override
            public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
                if (packet instanceof LevelChunkPacket) {
                    throw new RuntimeException("boom in step");
                }
                out.accept(packet);
            }
        };
        try (var session = new TranslationSession(Bedrock_v527.CODEC, Bedrock_v2259.CODEC, List.of(throwingStep), ignored -> {})) {
            BedrockPacketWrapper wrapper = BedrockPacketWrapper.create(58, 0, 0, chunk, null);
            try {
                List<BedrockPacketWrapper> out = session.clientbound(wrapper, ByteBufAllocator.DEFAULT);
                check("throwing step drops packet", out.isEmpty());
                out.forEach(BedrockPacketWrapper::release);
            } finally {
                wrapper.release();
            }
        }
        check("chunk buffer released after step exception", chunkBuf.refCnt() == 0);

        // 3. BridgeHandler.channelRead() Error on 2nd of 3 packets releases batch, inputs, and translated outputs
        testBridgeHandlerError(true);

        // 4. BridgeHandler.write() Error on 2nd of 3 packets releases batch, inputs, and translated outputs
        testBridgeHandlerError(false);

        System.gc();
        try {
            Thread.sleep(50);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        ByteBuf sweep = ByteBufAllocator.DEFAULT.buffer(1);
        sweep.release();
    }

    private static void testBridgeHandlerError(boolean inbound) {
        int[] seen = {0};
        ProtocolStep boomOnSecond = new ProtocolStep() {
            private void handle(BedrockPacket packet, Consumer<BedrockPacket> out) {
                seen[0]++;
                if (seen[0] == 2) {
                    throw new AssertionError("fatal error on 2nd packet");
                }
                out.accept(packet);
            }

            @Override
            public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
                handle(packet, out);
            }

            @Override
            public void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
                handle(packet, out);
            }
        };
        var session = new TranslationSession(Bedrock_v527.CODEC, Bedrock_v2259.CODEC, List.of(boomOnSecond), ignored -> {});
        var channel = new EmbeddedChannel(new BridgeHandler(session));

        var batch = BedrockBatchWrapper.newInstance();
        BedrockPacketWrapper w1 = sampleWrapper(inbound ? Bedrock_v2259.CODEC : Bedrock_v527.CODEC, inbound);
        BedrockPacketWrapper w2 = sampleWrapper(inbound ? Bedrock_v2259.CODEC : Bedrock_v527.CODEC, inbound);
        BedrockPacketWrapper w3 = sampleWrapper(inbound ? Bedrock_v2259.CODEC : Bedrock_v527.CODEC, inbound);
        batch.getPackets().add(w1);
        batch.getPackets().add(w2);
        batch.getPackets().add(w3);

        boolean threw = false;
        if (inbound) {
            try {
                channel.writeInbound(batch);
            } catch (AssertionError expected) {
                threw = true;
            }
        } else {
            var future = channel.writeOneOutbound(batch);
            threw = future.cause() instanceof AssertionError;
        }
        String dir = inbound ? "channelRead" : "write";
        check(dir + " propagates Error", threw);
        check(dir + " releases batch", batch.refCnt() == 0);
        check(dir + " releases packet 1", w1.refCnt() == 0);
        check(dir + " releases packet 2", w2.refCnt() == 0);
        check(dir + " releases packet 3", w3.refCnt() == 0);
        channel.finishAndReleaseAll();
    }

    private static BedrockPacketWrapper sampleWrapper(org.cloudburstmc.protocol.bedrock.codec.BedrockCodec codec,
                                                      boolean inbound) {
        BedrockPacket packet;
        if (inbound) {
            var status = new PlayStatusPacket();
            status.setStatus(PlayStatusPacket.Status.LOGIN_SUCCESS);
            packet = status;
        } else {
            var radius = new RequestChunkRadiusPacket();
            radius.setRadius(8);
            packet = radius;
        }
        int id = codec.getPacketDefinition(packet.getClass()).getId();
        ByteBuf buf = ByteBufAllocator.DEFAULT.buffer();
        try {
            VarInts.writeUnsignedInt(buf, id);
            codec.tryEncode(codec.createHelper(), buf, packet);
            return BedrockPacketWrapper.create(id, 0, 0, null, buf);
        } catch (Throwable t) {
            buf.release();
            throw t;
        }
    }

    static void handshake(org.cloudburstmc.protocol.bedrock.codec.BedrockCodec codec) {
        System.out.println("-- " + codec.getProtocolVersion());
        var session = new TranslationSession(codec, Bedrock_v2259.CODEC,
                Versions.steps(codec.getProtocolVersion(), 2259).orElseThrow(), System.out::println);
        session.loginUpgrader(p -> p.setAuthPayload(new org.cloudburstmc.protocol.bedrock.data.auth.TokenPayload("a.b.c", AuthType.SELF_SIGNED)));
        var channel = new EmbeddedChannel();
        channel.pipeline().addLast(CompressionCodec.NAME, new ChannelInboundHandlerAdapter());
        // As in the proxy: a batch collector sits between compression and the bridge; without it, there is nothing to compress.
        channel.pipeline().addLast("batch-encoder", new dev.waterdog.waterdogpe.network.connection.codec.batch.BedrockBatchEncoder());
        channel.pipeline().addLast("bridge", new BridgeHandler(session));

        var login = new LoginPacket();
        login.setProtocolVersion(codec.getProtocolVersion());
        login.setAuthPayload(new CertificateChainPayload(List.of("a.b.c"), AuthType.SELF_SIGNED));
        login.setClientJwt("a.b.c");
        var batch = BedrockBatchWrapper.newInstance();
        batch.getPackets().add(BedrockPacketWrapper.create(1, 0, 0, login, null));
        channel.writeOutbound(batch);

        BedrockBatchWrapper first = channel.readOutbound();
        try {
            check("першим іде RequestNetworkSettings", first != null && first.getPackets().get(0).getPacketId() == 193);
            check("Login притримано", channel.readOutbound() == null);
        } finally {
            if (first != null) first.release();
        }

        var settings = ByteBufAllocator.DEFAULT.buffer();
        VarInts.writeUnsignedInt(settings, 143);
        settings.writeShortLE(1).writeShortLE(0);
        var inbound = BedrockBatchWrapper.newInstance();
        inbound.getPackets().add(BedrockPacketWrapper.create(143, 0, 0, null, settings));
        channel.writeInbound(inbound);
        channel.checkException();

        BedrockBatchWrapper second = channel.readOutbound();
        try {
            check("Login відправлено після NetworkSettings", second != null && second.getPackets().get(0).getPacketId() == 1);
            check("проксі не бачить NetworkSettings", channel.readInbound() == null);
        } finally {
            if (second != null) second.release();
        }
        channel.finishAndReleaseAll();
    }

    static void check(String name, boolean ok) {
        System.out.println((ok ? "OK   " : "FAIL ") + name);
        if (!ok) System.exit(1);
    }
}
