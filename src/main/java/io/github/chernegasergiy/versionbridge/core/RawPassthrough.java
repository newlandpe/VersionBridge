package io.github.chernegasergiy.versionbridge.core;

import java.util.*;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** Decides which packets may be forwarded as raw bytes, without decoding. */
final class RawPassthrough {
    /**
     * Pure packets verified to have no TypeMap lookups, block/item IDs, or entity-filter hooks.
     * Raw passthrough activates only after StartGame is written and only when packet ID, recipient,
     * and exact serializer class match between client and server codecs.
     */
    private static final List<Class<? extends BedrockPacket>> RAW_PASSTHROUGH_PACKETS = List.of(
            NetworkStackLatencyPacket.class,
            SetTimePacket.class,
            ChunkRadiusUpdatedPacket.class,
            SetLocalPlayerAsInitializedPacket.class,
            NetworkChunkPublisherUpdatePacket.class,
            MovePlayerPacket.class
    );

    private final BitSet clientbound = new BitSet();
    private final BitSet serverbound = new BitSet();

    RawPassthrough(BedrockCodec clientCodec, BedrockCodec serverCodec) {
        for (Class<? extends BedrockPacket> cls : RAW_PASSTHROUGH_PACKETS) {
            var clientDef = clientCodec.getPacketDefinition(cls);
            var serverDef = serverCodec.getPacketDefinition(cls);
            if (clientDef == null || serverDef == null
                    || clientDef.getId() != serverDef.getId()
                    || clientDef.getSerializer().getClass() != serverDef.getSerializer().getClass()) {
                continue;
            }
            if (serverDef.getRecipient() != PacketRecipient.SERVER
                    && clientDef.getRecipient() != PacketRecipient.SERVER) {
                clientbound.set(clientDef.getId());
            }
            if (serverDef.getRecipient() != PacketRecipient.CLIENT
                    && clientDef.getRecipient() != PacketRecipient.CLIENT) {
                serverbound.set(clientDef.getId());
            }
        }
    }

    boolean allows(int packetId, boolean toClient) {
        return packetId >= 0 && (toClient ? clientbound : serverbound).get(packetId);
    }
}
