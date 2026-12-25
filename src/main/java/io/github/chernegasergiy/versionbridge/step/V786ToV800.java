package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import java.util.function.Consumer;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.BiomeDefinitionListPacket;

/** 1.21.70 ↔ 1.21.80: BiomeDefinitionList перейшов із NBT definitions на структуровані biomes. */
public final class V786ToV800 implements ProtocolStep {

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof BiomeDefinitionListPacket biomes) {
            LegacyFormats.convertBiomes(biomes);
        }
        out.accept(packet);
    }
}
