package io.github.chernegasergiy.versionbridge.core;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.ReferenceCounted;
import java.util.List;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.cloudburstmc.protocol.common.util.VarInts;

/** Encodes translated packets for one side and releases their payloads. */
final class PacketEncoder {
    private final BedrockCodec clientCodec;
    private final BedrockCodec serverCodec;
    private final BedrockCodecHelper clientWriteHelper;
    private final BedrockCodecHelper serverWriteHelper;
    private final CommandParamSanitizer commandParamSanitizer;
    private final CodecEventSanitizer codecEventSanitizer;
    private final WarningLog warnings;
    private final Runnable onStartGame;

    PacketEncoder(BedrockCodec clientCodec, BedrockCodec serverCodec, BedrockCodecHelper clientWriteHelper,
                  BedrockCodecHelper serverWriteHelper, WarningLog warnings, Runnable onStartGame) {
        this.clientCodec = clientCodec;
        this.serverCodec = serverCodec;
        this.clientWriteHelper = clientWriteHelper;
        this.serverWriteHelper = serverWriteHelper;
        this.commandParamSanitizer = CommandParamSanitizer.forCodec(clientCodec);
        this.codecEventSanitizer = CodecEventSanitizer.forCodec(clientCodec);
        this.warnings = warnings;
        this.onStartGame = onStartGame;
    }

    BedrockPacketWrapper write(BedrockPacket packet, boolean toClient, int sender, int target,
                                       ByteBufAllocator alloc) {
        BedrockCodec codec = toClient ? clientCodec : serverCodec;
        ByteBuf buf = null;
        try {
            if (packet instanceof UnknownPacket unknown) {
                String direction = toClient ? "server -> client" : "client -> server";
                BedrockCodec source = toClient ? serverCodec : clientCodec;
                warnings.once("unknown " + direction + " " + unknown.getPacketId(), "Dropped unknown packet " + direction + " id=0x"
                        + Integer.toHexString(unknown.getPacketId()) + " targetProtocol=" + codec.getProtocolVersion()
                        + " sourceDefinition=" + PacketDecoder.packetDefinition(source, unknown.getPacketId())
                        + " targetDefinition=" + PacketDecoder.packetDefinition(codec, unknown.getPacketId())
                        + " payloadBytes=" + unknown.getPayload().readableBytes());
                return null;
            }
            if (codec.getPacketDefinition(packet.getClass()) == null) {
                warnings.once(packet.getClass().getSimpleName() + " does not exist in protocol " + codec.getProtocolVersion());
                return null;
            }
            if (toClient && packet instanceof AvailableCommandsPacket commands && commandParamSanitizer != null) {
                commandParamSanitizer.sanitize(commands);
            }
            if (toClient && codecEventSanitizer != null && !codecEventSanitizer.sanitizeClientbound(packet)) {
                return null;
            }
            int id = codec.getPacketDefinition(packet.getClass()).getId();
            BedrockCodecHelper helper = toClient ? clientWriteHelper : serverWriteHelper;
            buf = alloc.buffer();
            VarInts.writeUnsignedInt(buf, id & 0x3ff | (sender & 3) << 10 | (target & 3) << 12);
            int headerLength = buf.readableBytes();
            try {
                codec.tryEncode(helper, buf, packet);
            } catch (Exception first) {
                List<String> filled = hasCause(first, NullPointerException.class)
                        ? MethodHandleNormalizer.fillNulls(packet) : List.of();
                if (filled.isEmpty()) {
                    throw first;
                }
                buf.clear();
                VarInts.writeUnsignedInt(buf, id & 0x3ff | (sender & 3) << 10 | (target & 3) << 12);
                headerLength = buf.readableBytes();
                codec.tryEncode(helper, buf, packet);
                warnings.once("Auto-filled null field(s) in " + packet.getClass().getSimpleName()
                        + " for protocol " + codec.getProtocolVersion() + ": " + filled);
            }
            BedrockPacketWrapper wrapper = BedrockPacketWrapper.create(id, sender, target, null, buf);
            wrapper.setHeaderLength((byte) headerLength);
            buf = null;
            if (toClient && packet instanceof StartGamePacket) {
                onStartGame.run();
            }
            return wrapper;
        } catch (Exception e) {
            warnings.once("Failed to encode " + packet.getClass().getSimpleName() + " for protocol "
                    + codec.getProtocolVersion() + ": " + e);
            return null;
        } finally {
            ReferenceCountUtil.safeRelease(buf);
            releaseIfLive(packet);
        }
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> target) {
        for (Throwable cur = error; cur != null; cur = cur.getCause()) {
            if (target.isInstance(cur)) {
                return true;
            }
        }
        return false;
    }

    static void releaseIfLive(Object obj) {
        if (obj instanceof ReferenceCounted rc && rc.refCnt() > 0) {
            ReferenceCountUtil.safeRelease(rc);
        }
    }
}
