package io.github.chernegasergiy.versionbridge.core;

import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.common.NamedDefinition;

/**
 * BlockDefinition produced by a translating read registry so downstream steps
 * and write helpers know the runtime ID has already been remapped.
 */
public record TranslatedBlockDefinition(int runtimeId, boolean known) implements BlockDefinition, NamedDefinition {
    @Override
    public String getIdentifier() {
        return "unknown";
    }

    @Override
    public int getRuntimeId() {
        return runtimeId;
    }
}
