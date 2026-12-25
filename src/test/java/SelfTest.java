import io.github.chernegasergiy.versionbridge.block.*;
import io.github.chernegasergiy.versionbridge.core.*;
import org.cloudburstmc.protocol.common.util.VarInts;
import org.cloudburstmc.protocol.bedrock.codec.v527.Bedrock_v527;
import org.cloudburstmc.protocol.bedrock.codec.v554.Bedrock_v554;
import org.cloudburstmc.protocol.bedrock.codec.v575.Bedrock_v575;
import org.cloudburstmc.protocol.bedrock.codec.v582.Bedrock_v582;
import io.netty.buffer.ByteBufAllocator;
import java.util.*;
import org.cloudburstmc.math.vector.*;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.v589.Bedrock_v589;
import org.cloudburstmc.protocol.bedrock.codec.v671.Bedrock_v671;
import org.cloudburstmc.protocol.bedrock.codec.v2225.Bedrock_v2225;
import org.cloudburstmc.protocol.bedrock.data.*;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.*;

public class SelfTest {
    static int failures;

    public static void main(String[] args) {
        for (BedrockCodec client : new BedrockCodec[]{Bedrock_v527.CODEC, Bedrock_v554.CODEC, Bedrock_v575.CODEC,
                Bedrock_v582.CODEC, Bedrock_v589.CODEC, Bedrock_v671.CODEC}) {
            var session = new TranslationSession(client, Bedrock_v2225.CODEC,
                    Versions.steps(client.getProtocolVersion(), 2225).orElseThrow(),
                    message -> System.out.println("  WARN " + message));
            var request = new RequestNetworkSettingsPacket();
            request.setProtocolVersion(client.getProtocolVersion());
            if (client.getProtocolVersion() >= 554) {
                check(client, "RequestNetworkSettings", session.serverbound(wrap(request), ByteBufAllocator.DEFAULT).size() == 1);
            } else {
                check(client, "RequestNetworkSettings (server format)",
                        session.requestNetworkSettings(ByteBufAllocator.DEFAULT) != null);
            }

            var input = new PlayerAuthInputPacket();
            input.setRotation(Vector3f.ZERO);
            input.setPosition(Vector3f.ZERO);
            input.setMotion(Vector2f.ZERO);
            input.setDelta(Vector3f.ZERO);
            input.setInputMode(InputMode.MOUSE);
            input.setPlayMode(ClientPlayMode.NORMAL);
            input.setInputInteractionModel(InputInteractionModel.CROSSHAIR);
            input.setAnalogMoveVector(Vector2f.ZERO);
            check(client, "PlayerAuthInput", session.serverbound(wrap(input), ByteBufAllocator.DEFAULT).size() == 1);

            var radius = new RequestChunkRadiusPacket();
            radius.setRadius(8);
            check(client, "RequestChunkRadius", session.serverbound(wrap(radius), ByteBufAllocator.DEFAULT).size() == 1);

            var status = new PlayStatusPacket();
            status.setStatus(PlayStatusPacket.Status.LOGIN_SUCCESS);
            check(client, "PlayStatus", session.clientbound(wrap(status), ByteBufAllocator.DEFAULT).size() == 1);
        }
        startGameAndItems();
        chunkRemap();
        check(Bedrock_v671.CODEC, "unsupported path is empty", Versions.defaults().path(503, 2225).isEmpty());
        System.exit(failures == 0 ? 0 : 1);
    }

    static void startGameAndItems() {
        var session = new TranslationSession(Bedrock_v671.CODEC, Bedrock_v2225.CODEC,
                Versions.defaults().path(671, 2225).orElseThrow(), message -> System.out.println("  WARN " + message));
        var start = fill(new StartGamePacket());
        start.setBlockNetworkIdsHashed(true);
        var held = session.clientbound(encoded(start), ByteBufAllocator.DEFAULT);
        check(Bedrock_v671.CODEC, "StartGame is held until item registry", held.isEmpty());
        var items = new ItemComponentPacket();
        items.getItems().add(new org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition(
                "minecraft:stone", 1, org.cloudburstmc.protocol.bedrock.data.inventory.ItemVersion.LEGACY, false,
                org.cloudburstmc.nbt.NbtMap.EMPTY));
        var released = session.clientbound(encoded(items), ByteBufAllocator.DEFAULT);
        check(Bedrock_v671.CODEC, "StartGame + ItemComponent released", released.size() == 2);
        var decoded = released.get(0).getPacketBuffer().retainedSlice();
        VarInts.readUnsignedInt(decoded);
        var helper = Bedrock_v671.CODEC.createHelper();
        helper.setEncodingSettings(org.cloudburstmc.protocol.bedrock.data.EncodingSettings.UNLIMITED);
        var sent = (StartGamePacket) Bedrock_v671.CODEC.tryDecode(helper, decoded, released.get(0).getPacketId());
        decoded.release();
        check(Bedrock_v671.CODEC, "server-authoritative block breaking", sent.isServerAuthoritativeBlockBreaking());
        rejectWithoutHashedIds();
    }

    static void rejectWithoutHashedIds() {
        var reasons = new ArrayList<String>();
        var session = new TranslationSession(Bedrock_v671.CODEC, Bedrock_v2225.CODEC,
                Versions.steps(671, 2225).orElseThrow(), message -> {}, reasons::add);
        var out = session.clientbound(encoded(fill(new StartGamePacket())), ByteBufAllocator.DEFAULT);
        check(Bedrock_v671.CODEC, "reject without hashed IDs", out.isEmpty() && reasons.size() == 1);
    }

    /** Палітра з одного блока: хеш повітря сервера -> порядковий ID клієнта 1.19.0. */
    static void chunkRemap() {
        int air = (int) 3690217760L;
        var mapping = BlockMapping.forProtocol(527);
        var data = ByteBufAllocator.DEFAULT.buffer();
        data.writeByte(9).writeByte(1).writeByte(-4).writeByte(1);
        VarInts.writeInt(data, air);
        data.writeByte(77); // хвіст (біоми) має лишитися
        var out = ChunkRewriter.rewrite(data, 1, mapping);
        out.skipBytes(4);
        int id = VarInts.readInt(out);
        check(Bedrock_v527.CODEC, "chunk air -> " + id, id == mapping.toClient(air) && id >= 0 && id < 9000
                && mapping.toServer(id) == air && out.readByte() == 77 && !out.isReadable());
    }

    static BedrockPacketWrapper encoded(BedrockPacket packet) {
        var helper = Bedrock_v2225.CODEC.createHelper();
        var buf = ByteBufAllocator.DEFAULT.buffer();
        int id = Bedrock_v2225.CODEC.getPacketDefinition(packet.getClass()).getId();
        org.cloudburstmc.protocol.common.util.VarInts.writeUnsignedInt(buf, id);
        Bedrock_v2225.CODEC.tryEncode(helper, buf, packet);
        return BedrockPacketWrapper.create(id, 0, 0, null, buf);
    }

    /** Заповнює порожні поля значеннями за замовчуванням. */
    static <T> T fill(T object) {
        try {
            for (var field : object.getClass().getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                if (field.get(object) != null) continue;
                Class<?> type = field.getType();
                if (type.isEnum()) field.set(object, type.getEnumConstants()[0]);
                else if (type == String.class || type == CharSequence.class) field.set(object, "");
                else if (type == java.util.UUID.class) field.set(object, new java.util.UUID(0, 0));
                else if (type == Vector3f.class) field.set(object, Vector3f.ZERO);
                else if (type == Vector3i.class) field.set(object, Vector3i.ZERO);
                else if (type == Vector2f.class) field.set(object, Vector2f.ZERO);
                else if (type == org.cloudburstmc.nbt.NbtMap.class) field.set(object, org.cloudburstmc.nbt.NbtMap.EMPTY);
                else if (type == org.cloudburstmc.protocol.common.util.OptionalBoolean.class) field.set(object, org.cloudburstmc.protocol.common.util.OptionalBoolean.empty());
                else if (type == java.util.OptionalInt.class) field.set(object, java.util.OptionalInt.empty());
                else if (type == java.util.Optional.class) field.set(object, java.util.Optional.empty());
            }
            return object;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** Обгортка без буфера, як у пакетів, створених самим проксі. */
    static BedrockPacketWrapper wrap(BedrockPacket packet) {
        return BedrockPacketWrapper.create(0, 0, 0, packet, null);
    }

    static void check(BedrockCodec codec, String name, boolean ok) {
        System.out.println((ok ? "OK   " : "FAIL ") + codec.getProtocolVersion() + " " + name);
        if (!ok) failures++;
    }
}
