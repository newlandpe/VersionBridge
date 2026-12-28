package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.github.chernegasergiy.versionbridge.content.KnownContent;
import io.github.chernegasergiy.versionbridge.content.KnownEntityRuntimeIds;
import io.github.chernegasergiy.versionbridge.core.TranslatedBlockDefinition;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtType;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** Tracks entities hidden from the client and translates entity metadata and identifiers. */
final class EntityRemapper {
    private static final String FALLING_BLOCK = "minecraft:falling_block";

    private final Set<Long> fallingBlocks = new HashSet<>();
    private final Set<Long> hiddenEntities = new HashSet<>();
    private final Map<Long, Long> uniqueToRuntime = new HashMap<>();
    private BlockMapping mapping;
    private KnownContent entities;
    private KnownEntityRuntimeIds entityRuntimeIds;

    void reset(BlockMapping mapping, int clientProtocol) {
        this.mapping = mapping;
        fallingBlocks.clear();
        hiddenEntities.clear();
        uniqueToRuntime.clear();
        entities = KnownContent.load("entities", clientProtocol);
        entityRuntimeIds = KnownEntityRuntimeIds.load(clientProtocol);
    }

    boolean hasEntityList() {
        return entities != null;
    }

    boolean isHidden(long runtimeId) {
        return hiddenEntities.contains(runtimeId);
    }

    /** @return false if the client does not know the entity and must not receive it */
    boolean add(AddEntityPacket entity, TranslationContext context) {
        uniqueToRuntime.put(entity.getUniqueEntityId(), entity.getRuntimeEntityId());
        if (entities != null && !entities.contains(entity.getIdentifier())) {
            hiddenEntities.add(entity.getRuntimeEntityId());
            return false;
        }
        if (FALLING_BLOCK.equals(entity.getIdentifier())) {
            fallingBlocks.add(entity.getRuntimeEntityId());
        }
        remapMetadata(entity.getMetadata(), entity.getRuntimeEntityId(), context);
        return true;
    }

    /** @return false if the removed entity was never shown to the client */
    boolean remove(RemoveEntityPacket packet) {
        Long runtimeId = uniqueToRuntime.remove(packet.getUniqueEntityId());
        if (runtimeId == null) {
            return true;
        }
        fallingBlocks.remove(runtimeId);
        return !hiddenEntities.remove(runtimeId);
    }

    void remapMetadata(EntityDataMap metadata, long entity, TranslationContext context) {
        context.sanitizeEntityData(metadata);
        if (mapping == null) return;
        for (var entry : metadata.entrySet()) {
            if (entry.getValue() instanceof BlockDefinition block && !(block instanceof TranslatedBlockDefinition)) {
                entry.setValue(ItemTranslator.definition(mapping.toClient(block.getRuntimeId())));
            }
        }
        Integer variant = fallingBlocks.contains(entity) ? metadata.get(EntityDataTypes.VARIANT) : null;
        if (variant != null) {
            metadata.put(EntityDataTypes.VARIANT, mapping.toClient(variant));
        }
    }

    void filterEntityIdentifiers(AvailableEntityIdentifiersPacket packet) {
        if (entities == null || packet.getIdentifiers() == null
                || !packet.getIdentifiers().containsKey("idlist", NbtType.LIST)) return;
        NbtMap identifiers = packet.getIdentifiers();
        List<NbtMap> known = new ArrayList<>();
        for (NbtMap entry : identifiers.getList("idlist", NbtType.COMPOUND)) {
            if (entities.contains(entry.getString("id"))) {
                Integer runtimeId = entityRuntimeIds == null ? null : entityRuntimeIds.runtimeId(entry.getString("id"));
                known.add(runtimeId == null ? entry : entry.toBuilder().putInt("rid", runtimeId).build());
            }
        }
        packet.setIdentifiers(identifiers.toBuilder()
                .putList("idlist", NbtType.COMPOUND, known).build());
    }
}
