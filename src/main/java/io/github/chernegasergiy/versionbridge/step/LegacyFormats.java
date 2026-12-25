package io.github.chernegasergiy.versionbridge.step;

import java.util.List;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtMapBuilder;
import org.cloudburstmc.protocol.bedrock.data.ScoreInfo;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** Пакети, де сервер 1.26 не заповнює поля, з яких пише кодек 1.19 і 1.20. */
final class LegacyFormats {

    static List<BedrockPacket> convert(BedrockPacket packet) {
        if (packet instanceof PlayerListPacket list && list.getAction() == null) {
            // Тепер дія в кожного запису, а старий формат має одну на весь пакет.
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
        if (packet instanceof BiomeDefinitionListPacket biomes && biomes.getDefinitions() == null
                && biomes.getBiomes() != null) {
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
        return List.of(packet);
    }

    private LegacyFormats() {
    }
}
