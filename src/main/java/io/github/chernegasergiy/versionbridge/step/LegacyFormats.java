package io.github.chernegasergiy.versionbridge.step;

import java.util.List;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtMapBuilder;
import org.cloudburstmc.protocol.bedrock.data.ScoreInfo;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** Packets where a newer server does not populate fields required by older codecs. */
final class LegacyFormats {

    static List<BedrockPacket> convert(BedrockPacket packet) {
        if (packet instanceof PlayerListPacket list && list.getAction() == null) {
            // The new format has an action per entry, while the old format has one per packet.
            var add = new PlayerListPacket();
            add.setAction(PlayerListPacket.Action.ADD);
            var remove = new PlayerListPacket();
            remove.setAction(PlayerListPacket.Action.REMOVE);
            for (var entry : list.getEntries()) {
                (entry.getAction() == PlayerListPacket.Action.REMOVE ? remove : add).getEntries().add(entry);
            }
            return add.getEntries().isEmpty() ? List.of(remove)
                    : remove.getEntries().isEmpty() ? List.of(add) : List.of(remove, add);
        }
        if (packet instanceof SetScorePacket score && score.getAction() == null) {
            var set = new SetScorePacket();
            set.setAction(SetScorePacket.Action.SET);
            var remove = new SetScorePacket();
            remove.setAction(SetScorePacket.Action.REMOVE);
            for (ScoreInfo info : score.getInfos()) {
                if (info.getType() == ScoreInfo.ScorerType.INVALID) {
                    String objective = info.getObjectiveId() == null ? "" : info.getObjectiveId();
                    remove.getInfos().add(new ScoreInfo(info.getScoreboardId(), objective, info.getScore()));
                } else {
                    set.getInfos().add(info);
                }
            }
            return set.getInfos().isEmpty() ? List.of(remove)
                    : remove.getInfos().isEmpty() ? List.of(set) : List.of(remove, set);
        }
        return List.of(packet);
    }

    static void convertBiomes(BiomeDefinitionListPacket biomes) {
        if (biomes.getDefinitions() == null && biomes.getBiomes() != null) {
            NbtMapBuilder root = NbtMap.builder();
            biomes.getBiomes().getDefinitions().forEach((name, biome) -> root.putCompound(name, NbtMap.builder()
                    .putFloat("temperature", biome.getTemperature())
                    .putFloat("downfall", biome.getDownfall())
                    .putFloat("depth", biome.getDepth())
                    .putFloat("scale", biome.getScale())
                    .putBoolean("rain", biome.isRain())
                    .build()));
            biomes.setDefinitions(root.build());
        }
    }

    private LegacyFormats() {
    }
}
