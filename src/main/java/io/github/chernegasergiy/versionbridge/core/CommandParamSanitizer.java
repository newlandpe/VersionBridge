package io.github.chernegasergiy.versionbridge.core;

import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockPacketDefinition;
import org.cloudburstmc.protocol.bedrock.codec.v291.serializer.AvailableCommandsSerializer_v291;
import org.cloudburstmc.protocol.bedrock.data.command.CommandData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandOverloadData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandParam;
import org.cloudburstmc.protocol.bedrock.data.command.CommandParamData;
import org.cloudburstmc.protocol.bedrock.packet.AvailableCommandsPacket;
import org.cloudburstmc.protocol.common.util.TypeMap;

/**
 * Replaces CommandParam types unsupported by the client's AvailableCommandsSerializer
 * with CommandParam.STRING so command autocomplete does not drop the entire packet.
 */
final class CommandParamSanitizer {
    private static final Field PARAM_TYPE_MAP_FIELD = findField(AvailableCommandsSerializer_v291.class, "paramTypeMap");
    private static final Map<Integer, CommandParamSanitizer> CACHE = new ConcurrentHashMap<>();

    private final Set<CommandParam> supported;

    static CommandParamSanitizer forCodec(BedrockCodec codec) {
        if (codec == null) {
            return null;
        }
        return CACHE.computeIfAbsent(codec.getProtocolVersion(), ignored -> create(codec));
    }

    private CommandParamSanitizer(Set<CommandParam> supported) {
        this.supported = supported;
    }

    void sanitize(AvailableCommandsPacket packet) {
        if (packet == null || supported.isEmpty()) {
            return;
        }
        for (CommandData command : packet.getCommands()) {
            if (command == null || command.getOverloads() == null) {
                continue;
            }
            for (CommandOverloadData overload : command.getOverloads()) {
                if (overload == null || overload.getOverloads() == null) {
                    continue;
                }
                for (CommandParamData param : overload.getOverloads()) {
                    if (param != null && param.getType() != null && !supported.contains(param.getType())) {
                        param.setType(CommandParam.STRING);
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static CommandParamSanitizer create(BedrockCodec codec) {
        Set<CommandParam> supported = new HashSet<>();
        if (PARAM_TYPE_MAP_FIELD == null) {
            return new CommandParamSanitizer(supported);
        }
        BedrockPacketDefinition<AvailableCommandsPacket> def = codec.getPacketDefinition(AvailableCommandsPacket.class);
        if (def == null || !(def.getSerializer() instanceof AvailableCommandsSerializer_v291 serializer)) {
            return new CommandParamSanitizer(supported);
        }
        try {
            Object raw = PARAM_TYPE_MAP_FIELD.get(serializer);
            if (raw instanceof TypeMap<?> typeMap) {
                ((TypeMap<CommandParam>) typeMap).forEach((id, param) -> {
                    if (param != null) {
                        supported.add(param);
                    }
                });
            }
        } catch (IllegalAccessException ignored) {
            return new CommandParamSanitizer(Set.of());
        }
        return new CommandParamSanitizer(supported);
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
