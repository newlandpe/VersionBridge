package io.github.chernegasergiy.versionbridge.waterdog;

import dev.waterdog.waterdogpe.network.connection.codec.compression.ProxiedCompressionCodec;
import dev.waterdog.waterdogpe.network.connection.codec.initializer.ProxiedSessionInitializer;
import io.github.chernegasergiy.versionbridge.core.TranslationSession;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import java.util.ArrayList;
import java.util.List;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionCodec;
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket;
import org.cloudburstmc.protocol.common.util.VarInts;

/**
 * Стоїть на з'єднанні з сервером одразу після пакетного кодека. Усе вище нього
 * (тобто сам WaterdogPE) бачить тільки версію клієнта.
 */
final class BridgeHandler extends ChannelDuplexHandler {
    private static final int NETWORK_SETTINGS_ID = 143;

    private final TranslationSession session;
    private static final int LOGIN_ID = 1;
    private static final int RAKNET = 11;

    /** Login клієнта до 1.19.30, що чекає на NetworkSettings. */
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
            // Рукостискання за клієнта, який його не знає: проксі цей пакет не бачить.
            batch.release();
            enableCompression(ctx, settings);
            BedrockBatchWrapper login = pendingLogin;
            pendingLogin = null;
            ctx.writeAndFlush(login);
            return;
        }
        if (!translate(ctx, batch, true)) {
            batch.release();
            return;
        }
        ctx.fireChannelRead(batch);
        // Проксі ввімкнув стиснення без префікса (як для клієнта до 1.20.60), а сервер 1.26 його чекає.
        if (settings != null && session.clientProtocol() < 649) {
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
        if (!translate(ctx, batch, false)) {
            batch.release();
            promise.setSuccess();
            return;
        }
        boolean login = batch.getPackets().stream().anyMatch(p -> p.getPacketId() == LOGIN_ID);
        if (login && session.clientProtocol() < 554) {
            pendingLogin = batch;
            promise.setSuccess();
            var out = BedrockBatchWrapper.newInstance();
            out.getPackets().add(session.requestNetworkSettings(ctx.alloc()));
            out.modify();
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

    /** @return false, якщо в батчі нічого не лишилося */
    private boolean translate(ChannelHandlerContext ctx, BedrockBatchWrapper batch, boolean toClient) {
        List<BedrockPacketWrapper> translated = new ArrayList<>(batch.getPackets().size());
        for (BedrockPacketWrapper packet : batch.getPackets()) {
            translated.addAll(toClient
                    ? session.clientbound(packet, ctx.alloc())
                    : session.serverbound(packet, ctx.alloc()));
            packet.release();
        }
        batch.getPackets().clear();
        batch.getPackets().addAll(translated);
        batch.modify();
        return !translated.isEmpty();
    }

    /** Цей пакет однаковий в усіх версіях, тож читаємо його напряму. */
    private static NetworkSettingsPacket networkSettings(BedrockBatchWrapper batch) {
        for (BedrockPacketWrapper wrapper : batch.getPackets()) {
            if (wrapper.getPacketId() == NETWORK_SETTINGS_ID && wrapper.getPacketBuffer() != null) {
                var buf = wrapper.getPacketBuffer().retainedSlice();
                try {
                    VarInts.readUnsignedInt(buf);
                    buf.readUnsignedShortLE(); // поріг стиснення
                    NetworkSettingsPacket packet = new NetworkSettingsPacket();
                    packet.setCompressionAlgorithm(switch (buf.readUnsignedShortLE()) {
                        case 0 -> PacketCompressionAlgorithm.ZLIB;
                        case 1 -> PacketCompressionAlgorithm.SNAPPY;
                        default -> PacketCompressionAlgorithm.NONE;
                    });
                    return packet;
                } finally {
                    buf.release();
                }
            }
        }
        return null;
    }
}
