package io.github.chernegasergiy.versionbridge.core;

import java.util.*;
import java.util.function.Consumer;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** -Dversionbridge.trace=true: logs every packet (for the test environment). */
final class PacketTrace {
    private PacketTrace() {
    }

    static void log(BedrockPacket packet, List<BedrockPacket> packets, boolean toClient, Consumer<String> logger) {
            // Log names only: Login content contains player tokens.
            logger.accept((toClient ? "S->C " : "C->S ") + packet.getClass().getSimpleName()
                    + " => " + packets.stream().map(p -> p.getClass().getSimpleName()).toList());
            for (BedrockPacket translated : packets) {
                if (translated instanceof StartGamePacket start) {
                    logger.accept("[VersionBridge] StartGame target details: hashed="
                            + start.isBlockNetworkIdsHashed() + ", blocks="
                            + (start.getBlockPalette() == null ? -1 : start.getBlockPalette().size())
                            + ", blockProperties=" + (start.getBlockProperties() == null ? -1 : start.getBlockProperties().size())
                            + ", items=" + (start.getItemDefinitions() == null ? -1 : start.getItemDefinitions().size())
                            + ", gamerules=" + (start.getGamerules() == null ? -1 : start.getGamerules().size())
                            + ", experiments=" + (start.getExperiments() == null ? -1 : start.getExperiments().size())
                            + ", dimension=" + start.getDimensionId() + ", generator=" + start.getGeneratorId()
                            + ", movement=" + start.getAuthoritativeMovementMode()
                            + ", clientSideGeneration=" + start.isClientSideGenerationEnabled()
                            + ", checksum=" + start.getBlockRegistryChecksum()
                            + ", blockPropertyNames=" + (start.getBlockProperties() == null ? "null"
                            : start.getBlockProperties().stream().map(p -> p.getName()).toList()));
                }
            }
    }
}
