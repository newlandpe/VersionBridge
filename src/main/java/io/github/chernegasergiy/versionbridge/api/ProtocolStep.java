package io.github.chernegasergiy.versionbridge.api;

import java.util.function.Consumer;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;

/**
 * The difference between two ADJACENT versions. Codecs translate field formats;
 * only content changes remain here. A step can modify a packet, drop it
 * (by not calling out), defer it, or produce multiple packets.
 * A separate instance is created for each connection, so state is allowed here.
 */
public interface ProtocolStep {

    /** From server (newer version) to client (older version). */
    default void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        out.accept(packet);
    }

    /** From client (older version) to server (newer version). */
    default void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        out.accept(packet);
    }

    /** Release deferred packets. */
    default void close() {
    }
}
