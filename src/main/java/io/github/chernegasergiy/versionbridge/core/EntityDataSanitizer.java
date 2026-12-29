package io.github.chernegasergiy.versionbridge.core;

import java.lang.reflect.Field;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.cloudburstmc.protocol.bedrock.codec.BaseBedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.codec.EntityDataTypeMap;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataType;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityFlag;
import org.cloudburstmc.protocol.bedrock.transformer.FlagTransformer;
import org.cloudburstmc.protocol.common.util.TypeMap;

/**
 * Strips EntityDataMap keys and EntityFlag bits not registered in the client
 * codec helper, avoiding manual per-version metadata allowlists.
 */
final class EntityDataSanitizer {
    private static final Field ENTITY_DATA_FIELD = findField(BaseBedrockCodecHelper.class, "entityData");
    private static final Field FLAG_TYPE_MAP_FIELD = findField(FlagTransformer.class, "typeMap");
    private static final Map<Class<?>, EntityDataSanitizer> CACHE = new ConcurrentHashMap<>();

    private final EntityDataTypeMap entityData;
    private final Set<EntityFlag> supportedFlags;
    private final Set<EntityFlag> supportedFlags2;

    static EntityDataSanitizer forHelper(BedrockCodecHelper helper) {
        if (helper == null) {
            return null;
        }
        return CACHE.computeIfAbsent(helper.getClass(), ignored -> create(helper));
    }

    private static EntityDataSanitizer create(BedrockCodecHelper helper) {
        EntityDataTypeMap map = extractEntityData(helper);
        if (map == null) {
            return null;
        }
        return new EntityDataSanitizer(
                map,
                extractFlags(map, EntityDataTypes.FLAGS),
                extractFlags(map, EntityDataTypes.FLAGS_2));
    }

    private EntityDataSanitizer(EntityDataTypeMap entityData,
                                Set<EntityFlag> supportedFlags,
                                Set<EntityFlag> supportedFlags2) {
        this.entityData = entityData;
        this.supportedFlags = supportedFlags;
        this.supportedFlags2 = supportedFlags2;
    }

    void sanitize(EntityDataMap metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return;
        }
        // Wire ID 2 decodes into both VARIANT and BLOCK (via BlockDefinitionTransformer).
        // Drop the duplicate BLOCK entry when VARIANT is present so non-falling-block
        // entities (e.g. villager_v2) keep their integer variant; EntityRemapper remaps
        // VARIANT explicitly for minecraft:falling_block.
        if (metadata.containsKey(EntityDataTypes.VARIANT)) {
            metadata.remove(EntityDataTypes.BLOCK);
        }
        Iterator<Map.Entry<EntityDataType<?>, Object>> it = metadata.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<EntityDataType<?>, Object> entry = it.next();
            EntityDataType<?> type = entry.getKey();
            if (entityData.fromType(type) == null) {
                it.remove();
                continue;
            }
            if ((type == EntityDataTypes.FLAGS || type == EntityDataTypes.FLAGS_2)
                    && entry.getValue() instanceof EnumMap<?, ?> flags) {
                Set<EntityFlag> allowed = type == EntityDataTypes.FLAGS ? supportedFlags : supportedFlags2;
                if (!allowed.isEmpty()) {
                    flags.keySet().removeIf(flag -> !allowed.contains(flag));
                }
            }
        }
    }

    private static EntityDataTypeMap extractEntityData(BedrockCodecHelper helper) {
        if (ENTITY_DATA_FIELD == null) {
            return null;
        }
        try {
            Object value = ENTITY_DATA_FIELD.get(helper);
            return value instanceof EntityDataTypeMap map ? map : null;
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Set<EntityFlag> extractFlags(EntityDataTypeMap map,
                                                EntityDataType<EnumMap<EntityFlag, Boolean>> type) {
        EnumSet<EntityFlag> supported = EnumSet.noneOf(EntityFlag.class);
        if (FLAG_TYPE_MAP_FIELD == null) {
            return supported;
        }
        EntityDataTypeMap.Definition<?> def = map.fromType(type);
        if (def == null || !(def.getTransformer() instanceof FlagTransformer transformer)) {
            return supported;
        }
        try {
            Object value = FLAG_TYPE_MAP_FIELD.get(transformer);
            if (value instanceof TypeMap<?> typeMap) {
                ((TypeMap<EntityFlag>) typeMap).forEach((id, flag) -> {
                    if (flag != null) {
                        supported.add(flag);
                    }
                });
            }
        } catch (IllegalAccessException ignored) {
            return EnumSet.noneOf(EntityFlag.class);
        }
        return supported;
    }

    private static Field findField(Class<?> owner, String name) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException | RuntimeException e) {
            return null;
        }
    }
}
