package io.github.chernegasergiy.versionbridge.core;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockPacketDefinition;
import org.cloudburstmc.protocol.bedrock.data.LevelEventType;
import org.cloudburstmc.protocol.bedrock.data.SoundEvent;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityEventType;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.EntityEventPacket;
import org.cloudburstmc.protocol.bedrock.packet.LevelEventPacket;
import org.cloudburstmc.protocol.bedrock.packet.LevelSoundEventPacket;
import org.cloudburstmc.protocol.common.util.TypeMap;

/**
 * Prevents serialization crashes when a newer server emits SoundEvent, LevelEvent,
 * or EntityEvent values missing from an older client's codec TypeMap.
 */
final class CodecEventSanitizer {
    private static final Map<Class<?>, CodecEventSanitizer> CACHE = new ConcurrentHashMap<>();
    private static final Map<SoundEvent, SoundEvent> SOUND_FALLBACKS = createSoundFallbacks();

    private final Set<SoundEvent> supportedSounds;
    private final Set<LevelEventType> supportedLevelEvents;
    private final Set<EntityEventType> supportedEntityEvents;

    private CodecEventSanitizer(Set<SoundEvent> supportedSounds,
                                Set<LevelEventType> supportedLevelEvents,
                                Set<EntityEventType> supportedEntityEvents) {
        this.supportedSounds = supportedSounds;
        this.supportedLevelEvents = supportedLevelEvents;
        this.supportedEntityEvents = supportedEntityEvents;
    }

    static CodecEventSanitizer forCodec(BedrockCodec codec) {
        if (codec == null) {
            return null;
        }
        return CACHE.computeIfAbsent(codec.getClass(), ignored -> create(codec));
    }

    private static CodecEventSanitizer create(BedrockCodec codec) {
        Set<SoundEvent> sounds = extractEnumSet(codec, LevelSoundEventPacket.class, SoundEvent.class);
        Set<LevelEventType> levelEvents = extractSet(codec, LevelEventPacket.class, LevelEventType.class);
        Set<EntityEventType> entityEvents = extractEnumSet(codec, EntityEventPacket.class, EntityEventType.class);
        return new CodecEventSanitizer(sounds, levelEvents, entityEvents);
    }

    boolean sanitizeClientbound(BedrockPacket packet) {
        if (packet instanceof LevelSoundEventPacket sound) {
            SoundEvent value = sound.getSound();
            if (value == null) {
                return false;
            }
            if (!supportedSounds.isEmpty() && !supportedSounds.contains(value)) {
                SoundEvent fallback = SOUND_FALLBACKS.get(value);
                if (fallback != null && supportedSounds.contains(fallback)) {
                    sound.setSound(fallback);
                    return true;
                }
                return false;
            }
            return true;
        }
        if (packet instanceof LevelEventPacket event) {
            LevelEventType type = event.getType();
            return type == null || supportedLevelEvents.isEmpty() || supportedLevelEvents.contains(type);
        }
        if (packet instanceof EntityEventPacket event) {
            EntityEventType type = event.getType();
            return type == null || supportedEntityEvents.isEmpty() || supportedEntityEvents.contains(type);
        }
        return true;
    }

    private static Map<SoundEvent, SoundEvent> createSoundFallbacks() {
        EnumMap<SoundEvent, SoundEvent> map = new EnumMap<>(SoundEvent.class);
        map.put(SoundEvent.BOTTLE_EMPTY, SoundEvent.BUCKET_EMPTY_WATER);
        map.put(SoundEvent.BOTTLE_FILL, SoundEvent.BUCKET_FILL_WATER);
        map.put(SoundEvent.SPONGE_ABSORB, SoundEvent.SPLASH);
        map.put(SoundEvent.WIND_CHARGE_BURST, SoundEvent.EXPLODE);
        return map;
    }

    private static <E extends Enum<E>> Set<E> extractEnumSet(
            BedrockCodec codec, Class<? extends BedrockPacket> packetClass, Class<E> elementType) {
        TypeMap<?> map = findTypeMap(codec, packetClass);
        if (map == null) {
            return Collections.emptySet();
        }
        EnumSet<E> supported = EnumSet.noneOf(elementType);
        map.forEach((id, value) -> {
            if (elementType.isInstance(value)) {
                supported.add(elementType.cast(value));
            }
        });
        return supported;
    }

    private static <T> Set<T> extractSet(
            BedrockCodec codec, Class<? extends BedrockPacket> packetClass, Class<T> elementType) {
        TypeMap<?> map = findTypeMap(codec, packetClass);
        if (map == null) {
            return Collections.emptySet();
        }
        Set<T> supported = new HashSet<>();
        map.forEach((id, value) -> {
            if (elementType.isInstance(value)) {
                supported.add(elementType.cast(value));
            }
        });
        return supported;
    }

    private static TypeMap<?> findTypeMap(BedrockCodec codec, Class<? extends BedrockPacket> packetClass) {
        BedrockPacketDefinition<?> def = codec.getPacketDefinition(packetClass);
        if (def == null || def.getSerializer() == null) {
            return null;
        }
        Object serializer = def.getSerializer();
        for (Class<?> c = serializer.getClass(); c != null; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (TypeMap.class.isAssignableFrom(field.getType())) {
                    try {
                        field.setAccessible(true);
                        Object value = field.get(serializer);
                        if (value instanceof TypeMap<?> typeMap) {
                            return typeMap;
                        }
                    } catch (IllegalAccessException | RuntimeException ignored) {
                        return null;
                    }
                }
            }
        }
        return null;
    }
}
