package io.github.chernegasergiy.versionbridge.core;

import java.util.*;
import java.util.function.IntFunction;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.data.EncodingSettings;
import org.cloudburstmc.protocol.bedrock.data.definitions.*;
import org.cloudburstmc.protocol.common.Definition;
import org.cloudburstmc.protocol.common.DefinitionRegistry;

/** Lenient definition registries and codec helpers: unknown runtime IDs get placeholders. */
final class DefinitionRegistries {
    private DefinitionRegistries() {
    }

    static DefinitionRegistry<ItemDefinition> itemRegistry(Collection<ItemDefinition> definitions) {
        Map<Integer, ItemDefinition> byId = new HashMap<>();
        Map<String, ItemDefinition> byName = new HashMap<>();
        definitions.forEach(d -> {
            byId.put(d.getRuntimeId(), d);
            if (d.getIdentifier() != null) {
                byName.put(d.getIdentifier(), d);
            }
        });
        return itemRegistry(byId, byName);
    }

    static DefinitionRegistry<ItemDefinition> itemRegistry(
            Map<Integer, ItemDefinition> byId, Map<String, ItemDefinition> byName) {
        return new DefinitionRegistry<ItemDefinition>() {
            @Override
            public ItemDefinition getDefinition(int runtimeId) {
                return byId.computeIfAbsent(runtimeId, id -> new SimpleItemDefinition("unknown", id, false));
            }

            @Override
            public ItemDefinition getDefinition(String identifier) {
                return byName.get(identifier);
            }

            @Override
            public boolean isRegistered(ItemDefinition definition) {
                return true;
            }
        };
    }

    static <D extends Definition> DefinitionRegistry<D> registry(
            Map<Integer, D> known, IntFunction<D> fallback) {
        return new DefinitionRegistry<D>() {
            @Override
            public D getDefinition(int runtimeId) {
                return known.computeIfAbsent(runtimeId, fallback::apply);
            }

            @Override
            public boolean isRegistered(D definition) {
                return true;
            }
        };
    }

    static BedrockCodecHelper newHelper(BedrockCodec codec) {
        BedrockCodecHelper helper = codec.createHelper();
        helper.setEncodingSettings(EncodingSettings.UNLIMITED);
        helper.setItemDefinitions(itemRegistry(new HashMap<>(), new HashMap<>()));
        helper.setBlockDefinitions(DefinitionRegistries.<BlockDefinition>registry(new HashMap<>(),
                id -> new SimpleBlockDefinition("unknown", id, NbtMap.EMPTY)));
        return helper;
    }
}
