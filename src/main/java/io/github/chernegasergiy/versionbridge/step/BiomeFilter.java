package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.content.KnownContent;
import java.util.HashMap;
import java.util.Map;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitions;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** Removes biome definitions unknown to the client. */
final class BiomeFilter {
    private KnownContent biomes;

    void reset(int clientProtocol) {
        biomes = KnownContent.load("biomes", clientProtocol);
    }

    void filterBiomeDefinitions(BiomeDefinitionListPacket packet) {
        if (biomes == null) return;
        if (packet.getDefinitions() != null) {
            NbtMap definitions = packet.getDefinitions();
            var builder = NbtMap.builder();
            definitions.forEach((name, value) -> {
                if (knownBiome(name)) builder.put(name, value);
            });
            packet.setDefinitions(builder.build());
        }
        if (packet.getBiomes() != null) {
            Map<String, org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitionData> definitions =
                    new HashMap<>(packet.getBiomes().getDefinitions());
            definitions.keySet().removeIf(name -> !knownBiome(name));
            packet.setBiomes(new BiomeDefinitions(definitions));
        }
    }

    private boolean knownBiome(String name) {
        if (biomes.contains(name)) return true;
        int namespace = name.indexOf(':');
        return namespace >= 0 && biomes.contains(name.substring(namespace + 1));
    }
}
