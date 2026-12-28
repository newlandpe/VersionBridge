package io.github.chernegasergiy.versionbridge.core;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.util.ReferenceCountUtil;
import java.util.function.Consumer;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.cloudburstmc.protocol.common.util.VarInts;

/** Decodes packets of one direction, retrying with the other side's codec when the source codec cannot. */
final class PacketDecoder {
    private final Consumer<String> warnOnce;

    PacketDecoder(Consumer<String> warnOnce) {
        this.warnOnce = warnOnce;
    }

    BedrockPacket read(BedrockPacketWrapper wrapper, BedrockCodec codec, BedrockCodecHelper encodeHelper,
                               BedrockCodecHelper decodeHelper, BedrockCodec fallback, BedrockCodecHelper fallbackHelper,
                               PacketRecipient recipient, ByteBufAllocator alloc) {
        ByteBuf buf;
        int id = wrapper.getPacketId();
        if (wrapper.getPacketBuffer() != null) {
            buf = wrapper.getPacketBuffer().retainedSlice();
            try {
                VarInts.readUnsignedInt(buf); // header
                return decodeWithFallback(id, buf, codec, decodeHelper, fallback, fallbackHelper, recipient);
            } finally {
                ReferenceCountUtil.safeRelease(buf);
            }
        }
        // The proxy created an object without a buffer: serialize it to get an independent copy.
        BedrockPacket source = wrapper.getPacket();
        if (source instanceof UnknownPacket unknown) {
            id = unknown.getPacketId();
            buf = unknown.getPayload().retainedDuplicate();
            try {
                return decodeWithFallback(id, buf, codec, decodeHelper, fallback, fallbackHelper, recipient);
            } finally {
                ReferenceCountUtil.safeRelease(buf);
            }
        }
        id = codec.getPacketDefinition(source.getClass()).getId();
        buf = alloc.buffer();
        try {
            codec.tryEncode(encodeHelper, buf, source);
            return decodeWithFallback(id, buf, codec, decodeHelper, fallback, fallbackHelper, recipient);
        } finally {
            ReferenceCountUtil.safeRelease(buf);
        }
    }

    private BedrockPacket decodeWithFallback(int id, ByteBuf buf, BedrockCodec codec, BedrockCodecHelper helper,
                                             BedrockCodec fallback, BedrockCodecHelper fallbackHelper,
                                             PacketRecipient recipient) {
        BedrockPacket packet = codec.tryDecode(helper, buf, id, recipient);
        if (!(packet instanceof UnknownPacket unknown)) {
            return packet;
        }
        if (fallback.getPacketDefinition(id) == null) {
            warnOnce.accept("Cannot recover unknown packet id=0x" + Integer.toHexString(id)
                    + " sourceProtocol=" + codec.getProtocolVersion()
                    + " sourceDefinition=" + packetDefinition(codec, id)
                    + " fallbackProtocol=" + fallback.getProtocolVersion()
                    + " fallbackDefinition=" + packetDefinition(fallback, id)
                    + " recipient=" + recipient);
            return packet;
        }

        ByteBuf fallbackBuffer = unknown.getPayload().retainedDuplicate();
        unknown.release();
        try {
            BedrockPacket recovered = fallback.tryDecode(fallbackHelper, fallbackBuffer, id, recipient);
            warnOnce.accept("Packet 0x" + Integer.toHexString(id) + " decoded with fallback codec "
                    + fallback.getProtocolVersion() + " after protocol " + codec.getProtocolVersion()
                    + " returned UnknownPacket");
            return recovered;
        } finally {
            ReferenceCountUtil.safeRelease(fallbackBuffer);
        }
    }

    static String packetDefinition(BedrockCodec codec, int id) {
        var definition = codec.getPacketDefinition(id);
        return definition == null ? "missing" : definition.getFactory().get().getClass().getSimpleName()
                + "/" + definition.getRecipient();
    }
}
