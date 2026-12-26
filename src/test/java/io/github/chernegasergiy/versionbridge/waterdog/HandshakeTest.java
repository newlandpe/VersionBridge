package io.github.chernegasergiy.versionbridge.waterdog;

import io.github.chernegasergiy.versionbridge.core.*;
import io.netty.buffer.ByteBufAllocator;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.cloudburstmc.protocol.bedrock.codec.v2259.Bedrock_v2259;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionCodec;
import org.cloudburstmc.protocol.common.util.VarInts;
import org.cloudburstmc.protocol.bedrock.data.auth.AuthType;
import org.cloudburstmc.protocol.bedrock.data.auth.CertificateChainPayload;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import java.util.List;

/** A 1.19.0 client's Login must wait for the server to respond with NetworkSettings. */
public class HandshakeTest {
    public static void main(String[] args) {
        for (var version : dev.waterdog.waterdogpe.network.protocol.ProtocolVersion.values()) {
            int protocol = version.getProtocol();
            if (protocol >= 475 && protocol < 554) handshake(version.getCodec());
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
        check("першим іде RequestNetworkSettings", first != null && first.getPackets().get(0).getPacketId() == 193);
        check("Login притримано", channel.readOutbound() == null);

        var settings = ByteBufAllocator.DEFAULT.buffer();
        VarInts.writeUnsignedInt(settings, 143);
        settings.writeShortLE(1).writeShortLE(0);
        var inbound = BedrockBatchWrapper.newInstance();
        inbound.getPackets().add(BedrockPacketWrapper.create(143, 0, 0, null, settings));
        channel.writeInbound(inbound);
        channel.checkException();

        BedrockBatchWrapper second = channel.readOutbound();
        check("Login відправлено після NetworkSettings", second != null && second.getPackets().get(0).getPacketId() == 1);
        check("проксі не бачить NetworkSettings", channel.readInbound() == null);
        channel.finishAndReleaseAll();
    }

    static void check(String name, boolean ok) {
        System.out.println((ok ? "OK   " : "FAIL ") + name);
        if (!ok) System.exit(1);
    }
}
