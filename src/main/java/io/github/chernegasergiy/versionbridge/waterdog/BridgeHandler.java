package io.github.chernegasergiy.versionbridge.waterdog;

import io.github.chernegasergiy.versionbridge.api.ProtocolVersions;
import dev.waterdog.waterdogpe.network.connection.codec.compression.ProxiedCompressionCodec;
import dev.waterdog.waterdogpe.network.connection.codec.initializer.ProxiedSessionInitializer;
import io.github.chernegasergiy.versionbridge.core.TranslationSession;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;
import java.util.ArrayList;
import java.util.List;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionCodec;
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket;
import org.cloudburstmc.protocol.common.util.VarInts;

/**
 * Sits on the server connection immediately after the packet codec. Everything above it
 * (that is, WaterdogPE itself) sees only the client version.
 */
final class BridgeHandler extends ChannelDuplexHandler {
    private static final int NETWORK_SETTINGS_ID = 143;

    private final TranslationSession session;
    private static final int LOGIN_ID = 1;
    private static final int RAKNET = 11;

    /** Login packet from a client before 1.19.30, waiting for NetworkSettings. */
    private BedrockBatchWrapper pendingLogin;

    BridgeHandler(TranslationSession session) {
        this.session = session;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object message) {
        if (!(message instanceof BedrockBatchWrapper batch)) {
            ctx.fireChannelRead(message);
            return;
        }
        NetworkSettingsPacket settings = networkSettings(batch);
        if (settings != null && pendingLogin != null) {
            // Perform the handshake for a client that does not know it; the proxy does not see this packet.
            batch.release();
            enableCompression(ctx, settings);
            BedrockBatchWrapper login = pendingLogin;
            pendingLogin = null;
            ctx.writeAndFlush(login);
            return;
        }
        boolean kept;
        try {
            kept = translate(ctx, batch, true);
        } catch (Throwable t) {
            ReferenceCountUtil.safeRelease(batch);
            throw t;
        }
        if (!kept) {
            ReferenceCountUtil.safeRelease(batch);
            return;
        }
        ctx.fireChannelRead(batch);
        // The proxy enabled compression without a prefix (as for clients before 1.20.60), but server 1.26 expects one.
        if (settings != null && session.clientProtocol() < ProtocolVersions.V1_20_60) {
            enableCompression(ctx, settings);
        }
    }

    private static void enableCompression(ChannelHandlerContext ctx, NetworkSettingsPacket settings) {
        ctx.pipeline().replace(CompressionCodec.NAME, CompressionCodec.NAME, new ProxiedCompressionCodec(
                ProxiedSessionInitializer.getCompressionStrategy(
                        settings.getCompressionAlgorithm(), RAKNET, false), true));
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
        if (!(message instanceof BedrockBatchWrapper batch)) {
            ctx.write(message, promise);
            return;
        }
        boolean kept;
        try {
            kept = translate(ctx, batch, false);
        } catch (Throwable t) {
            ReferenceCountUtil.safeRelease(batch);
            throw t;
        }
        if (!kept) {
            ReferenceCountUtil.safeRelease(batch);
            promise.setSuccess();
            return;
        }
        boolean login = batch.getPackets().stream().anyMatch(p -> p.getPacketId() == LOGIN_ID);
        if (login && session.clientProtocol() < ProtocolVersions.V1_19_30) {
            pendingLogin = batch;
            var out = BedrockBatchWrapper.newInstance();
            try {
                out.getPackets().add(session.requestNetworkSettings(ctx.alloc()));
                out.modify();
            } catch (Throwable t) {
                pendingLogin = null;
                ReferenceCountUtil.safeRelease(batch);
                ReferenceCountUtil.safeRelease(out);
                throw t;
            }
            promise.setSuccess();
            ctx.write(out);
            return;
        }
        ctx.write(batch, promise);
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        if (pendingLogin != null) {
            pendingLogin.release();
            pendingLogin = null;
        }
        session.close();
    }

    /** @return false if nothing remains in the batch */
    private boolean translate(ChannelHandlerContext ctx, BedrockBatchWrapper batch, boolean toClient) {
        List<BedrockPacketWrapper> source = batch.getPackets();
        List<BedrockPacketWrapper> translated = new ArrayList<>(source.size());
        int index = 0;
        try {
            for (; index < source.size(); index++) {
                BedrockPacketWrapper packet = source.get(index);
                try {
                    translated.addAll(toClient
                            ? session.clientbound(packet, ctx.alloc())
                            : session.serverbound(packet, ctx.alloc()));
                } finally {
                    ReferenceCountUtil.safeRelease(packet);
                }
            }
        } catch (Throwable t) {
            for (int i = index + 1; i < source.size(); i++) {
                ReferenceCountUtil.safeRelease(source.get(i));
            }
            for (BedrockPacketWrapper out : translated) {
                ReferenceCountUtil.safeRelease(out);
            }
            source.clear();
            throw t;
        }
        source.clear();
        source.addAll(translated);
        batch.modify();
        return !translated.isEmpty();
    }

    /** This packet is the same in all versions, so read it directly. */
    private static NetworkSettingsPacket networkSettings(BedrockBatchWrapper batch) {
        for (BedrockPacketWrapper wrapper : batch.getPackets()) {
            if (wrapper.getPacketId() == NETWORK_SETTINGS_ID && wrapper.getPacketBuffer() != null) {
                var buf = wrapper.getPacketBuffer().retainedSlice();
                try {
                    VarInts.readUnsignedInt(buf);
                    buf.readUnsignedShortLE(); // compression threshold
                    NetworkSettingsPacket packet = new NetworkSettingsPacket();
                    packet.setCompressionAlgorithm(switch (buf.readUnsignedShortLE()) {
                        case 0 -> PacketCompressionAlgorithm.ZLIB;
                        case 1 -> PacketCompressionAlgorithm.SNAPPY;
                        default -> PacketCompressionAlgorithm.NONE;
                    });
                    return packet;
                } finally {
                    ReferenceCountUtil.safeRelease(buf);
                }
            }
        }
        return null;
    }
}
