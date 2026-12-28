package io.github.chernegasergiy.versionbridge.core;

import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.common.DefinitionRegistry;
import org.cloudburstmc.protocol.common.NamedDefinition;

/**
 * One end of the connection: its codec, the helper that writes untranslated packets
 * and the helper that decodes them. Both helpers share the same registries.
 */
record Side(BedrockCodec codec, BedrockCodecHelper rawHelper, BedrockCodecHelper readHelper) {

    static Side of(BedrockCodec codec) {
        return new Side(codec, DefinitionRegistries.newHelper(codec), DefinitionRegistries.newHelper(codec));
    }

    void itemDefinitions(DefinitionRegistry<ItemDefinition> registry) {
        rawHelper.setItemDefinitions(registry);
        readHelper.setItemDefinitions(registry);
    }

    void cameraPresetDefinitions(DefinitionRegistry<NamedDefinition> registry) {
        rawHelper.setCameraPresetDefinitions(registry);
        readHelper.setCameraPresetDefinitions(registry);
    }

    int protocol() {
        return codec.getProtocolVersion();
    }
}
