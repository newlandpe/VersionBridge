package io.github.chernegasergiy.versionbridge.core;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackClientResponsePacket;
import org.cloudburstmc.protocol.common.util.OptionalBoolean;

/**
 * Cached MethodHandle NPE-fallback normalizer that fills safe non-trigger null fields
 * on a packet class if encoding fails with NullPointerException.
 */
final class MethodHandleNormalizer {
    private record FieldAccessor(String name, MethodHandle getter, MethodHandle setter, Object defaultValue) {
    }

    private static final Map<Class<?>, List<FieldAccessor>> CACHE = new ConcurrentHashMap<>();
    private static final UUID ZERO_UUID = new UUID(0, 0);

    private MethodHandleNormalizer() {
    }

    /** @return names of the fields that were filled; empty if none */
    static List<String> fillNulls(BedrockPacket packet) {
        List<FieldAccessor> accessors = CACHE.computeIfAbsent(packet.getClass(), MethodHandleNormalizer::build);
        List<String> filled = new ArrayList<>();
        for (FieldAccessor accessor : accessors) {
            try {
                if (accessor.getter.invoke(packet) == null) {
                    accessor.setter.invoke(packet, accessor.defaultValue);
                    filled.add(accessor.name);
                }
            } catch (Error e) {
                throw e;
            } catch (Throwable ignored) {
                // Skip fields that cannot be accessed cleanly.
            }
        }
        return filled;
    }

    private static List<FieldAccessor> build(Class<?> cls) {
        List<FieldAccessor> list = new ArrayList<>();
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                int mods = field.getModifiers();
                if (Modifier.isStatic(mods) || Modifier.isFinal(mods)) {
                    continue;
                }
                Object defaultValue = defaultFor(field.getType());
                if (defaultValue == null) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    MethodHandle getter = lookup.unreflectGetter(field);
                    MethodHandle setter = lookup.unreflectSetter(field);
                    list.add(new FieldAccessor(field.getName(), getter, setter, defaultValue));
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Ignore inaccessible fields.
                }
            }
        }
        return list;
    }

    private static Object defaultFor(Class<?> type) {
        if (type == String.class || type == CharSequence.class) return "";
        if (type == Vector3f.class) return Vector3f.ZERO;
        if (type == Vector3i.class) return Vector3i.ZERO;
        if (type == Vector2f.class) return Vector2f.ZERO;
        if (type == ItemData.class) return ItemData.AIR;
        if (type == NbtMap.class) return NbtMap.EMPTY;
        if (type == Optional.class) return Optional.empty();
        if (type == OptionalInt.class) return OptionalInt.empty();
        if (type == OptionalBoolean.class) return OptionalBoolean.empty();
        if (type == UUID.class) return ZERO_UUID;
        if (type.isEnum() && type != ResourcePackClientResponsePacket.Status.class) {
            Object[] constants = type.getEnumConstants();
            if (constants != null && constants.length > 0) {
                return constants[0];
            }
        }
        return null;
    }
}
