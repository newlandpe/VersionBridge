import io.github.chernegasergiy.versionbridge.block.*;
import io.github.chernegasergiy.versionbridge.core.*;
import io.netty.buffer.ByteBufAllocator;
import java.util.*;
import org.cloudburstmc.math.vector.*;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.v1001.Bedrock_v1001;
import org.cloudburstmc.protocol.bedrock.codec.v2168.Bedrock_v2168;
import org.cloudburstmc.protocol.bedrock.codec.v2193.Bedrock_v2193;
import org.cloudburstmc.protocol.bedrock.codec.v2225.Bedrock_v2225;
import org.cloudburstmc.protocol.bedrock.codec.v2259.Bedrock_v2259;
import org.cloudburstmc.protocol.bedrock.codec.v475.Bedrock_v475;
import org.cloudburstmc.protocol.bedrock.codec.v486.Bedrock_v486;
import org.cloudburstmc.protocol.bedrock.codec.v503.Bedrock_v503;
import org.cloudburstmc.protocol.bedrock.codec.v527.Bedrock_v527;
import org.cloudburstmc.protocol.bedrock.codec.v554.Bedrock_v554;
import org.cloudburstmc.protocol.bedrock.codec.v575.Bedrock_v575;
import org.cloudburstmc.protocol.bedrock.codec.v582.Bedrock_v582;
import org.cloudburstmc.protocol.bedrock.codec.v589.Bedrock_v589;
import org.cloudburstmc.protocol.bedrock.codec.v671.Bedrock_v671;
import org.cloudburstmc.protocol.bedrock.codec.v766.Bedrock_v766;
import org.cloudburstmc.protocol.bedrock.codec.v776.Bedrock_v776;
import org.cloudburstmc.protocol.bedrock.codec.v800.Bedrock_v800;
import org.cloudburstmc.protocol.bedrock.data.*;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemVersion;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.cloudburstmc.protocol.common.util.VarInts;

public class SelfTest {
    static int failures;

    public static void main(String[] args) {
        var renames = io.github.chernegasergiy.versionbridge.content.ItemRenames.load(527);
        var wool = renames.toClient("minecraft:orange_wool");
        if (wool == null || !wool.name().equals("minecraft:wool") || wool.meta() != 1
                || !"minecraft:orange_wool".equals(renames.splitToServer("minecraft:wool", 1))) {
            throw new AssertionError("item rename round trip failed for orange_wool");
        }
        if (renames.toClient("minecraft:spruce_log").meta() != 1
                || !"minecraft:spruce_log".equals(renames.splitToServer("minecraft:log", 1))
                || !"minecraft:spruce_log".equals(renames.splitToServer("minecraft:log", 5))) {
            throw new AssertionError("legacy meta variants must map back to the server item");
        }
        for (String missing : new String[]{"pale_oak_boat", "cherry_boat", "bamboo_raft", "piglin_head",
                "sulfur_cube_bucket"}) {
            if (renames.toClient("minecraft:" + missing) != null) {
                throw new AssertionError("1.19 client must not receive a legacy alias for " + missing);
            }
        }
        var offer = org.cloudburstmc.nbt.NbtMap.builder()
                .putString("Name", "minecraft:orange_wool").putByte("Count", (byte) 1).build();
        var legacy = io.github.chernegasergiy.versionbridge.step.ContentRemapStep.toLegacyTradeItem(offer, renames);
        if (!legacy.getString("Name").equals("minecraft:wool") || legacy.getShort("Damage") != 1
                || legacy.getByte("Count") != 1) {
            throw new AssertionError("villager trade item was not renamed");
        }

        for (BedrockCodec client : new BedrockCodec[]{
                Bedrock_v475.CODEC, Bedrock_v486.CODEC, Bedrock_v503.CODEC,
                Bedrock_v527.CODEC, Bedrock_v554.CODEC, Bedrock_v575.CODEC,
                Bedrock_v582.CODEC, Bedrock_v589.CODEC, Bedrock_v671.CODEC,
                Bedrock_v766.CODEC, Bedrock_v776.CODEC, Bedrock_v800.CODEC,
                Bedrock_v1001.CODEC, Bedrock_v2168.CODEC, Bedrock_v2193.CODEC,
                Bedrock_v2225.CODEC}) {
            var session = new TranslationSession(client, Bedrock_v2259.CODEC,
                    Versions.steps(client.getProtocolVersion(), 2259).orElseThrow(),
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
            input.setInteractRotation(Vector2f.ZERO);
            input.setCameraOrientation(Vector3f.ZERO);
            input.setRawMoveVector(Vector2f.ZERO);
            check(client, "PlayerAuthInput", session.serverbound(wrap(input), ByteBufAllocator.DEFAULT).size() == 1);

            var radius = new RequestChunkRadiusPacket();
            radius.setRadius(8);
            check(client, "RequestChunkRadius", session.serverbound(wrap(radius), ByteBufAllocator.DEFAULT).size() == 1);

            var status = new PlayStatusPacket();
            status.setStatus(PlayStatusPacket.Status.LOGIN_SUCCESS);
            check(client, "PlayStatus", session.clientbound(wrap(status), ByteBufAllocator.DEFAULT).size() == 1);
        }
        startGameAndItemsLegacy();
        startGameAndItemsModern();
        chatToText();
        chunkRemap();
        chunkBiomeRemap();
        chunkLegacySignRemap();
        chunkDowngradeV9ToV8();
        rawPassthrough();
        consumablesSoundsAndSkins();
        check(Bedrock_v671.CODEC, "unsupported path is empty", Versions.defaults().path(465, 2259).isEmpty());
        System.exit(failures == 0 ? 0 : 1);
    }

    static void startGameAndItemsLegacy() {
        var session = new TranslationSession(Bedrock_v671.CODEC, Bedrock_v2259.CODEC,
                Versions.defaults().path(671, 2259).orElseThrow(), message -> System.out.println("  WARN " + message));
        var start = fill(new StartGamePacket());
        start.setBlockNetworkIdsHashed(true);
        var held = session.clientbound(encoded(start), ByteBufAllocator.DEFAULT);
        check(Bedrock_v671.CODEC, "StartGame is held until item registry", held.isEmpty());
        var items = new ItemComponentPacket();
        items.getItems().add(new SimpleItemDefinition("minecraft:stone", 1, ItemVersion.LEGACY, false, NbtMap.EMPTY));
        var released = session.clientbound(encoded(items), ByteBufAllocator.DEFAULT);
        check(Bedrock_v671.CODEC, "StartGame + ItemComponent released", released.size() == 2);
        var decoded = released.get(0).getPacketBuffer().retainedSlice();
        VarInts.readUnsignedInt(decoded);
        var helper = Bedrock_v671.CODEC.createHelper();
        helper.setEncodingSettings(EncodingSettings.UNLIMITED);
        var sent = (StartGamePacket) Bedrock_v671.CODEC.tryDecode(helper, decoded, released.get(0).getPacketId());
        decoded.release();
        check(Bedrock_v671.CODEC, "server-authoritative block breaking", sent.isServerAuthoritativeBlockBreaking());
        check(Bedrock_v671.CODEC, "items embedded in StartGame", !sent.getItemDefinitions().isEmpty());
        released.forEach(BedrockPacketWrapper::release);
        rejectWithoutHashedIds();
    }

    static void startGameAndItemsModern() {
        var session = new TranslationSession(Bedrock_v1001.CODEC, Bedrock_v2259.CODEC,
                Versions.steps(1001, 2259).orElseThrow(), message -> System.out.println("  WARN " + message));
        var start = fill(new StartGamePacket());
        start.setBlockNetworkIdsHashed(true);
        var out = session.clientbound(encoded(start), ByteBufAllocator.DEFAULT);
        check(Bedrock_v1001.CODEC, "StartGame emitted immediately", out.size() == 1);
        out.forEach(BedrockPacketWrapper::release);
        var items = new ItemComponentPacket();
        items.getItems().add(new SimpleItemDefinition("minecraft:stone", 1, ItemVersion.LEGACY, false, NbtMap.EMPTY));
        var itemOut = session.clientbound(encoded(items), ByteBufAllocator.DEFAULT);
        check(Bedrock_v1001.CODEC, "ItemComponent emitted intact", itemOut.size() == 1);
        itemOut.forEach(BedrockPacketWrapper::release);
    }

    static void chatToText() {
        var session = new TranslationSession(Bedrock_v1001.CODEC, Bedrock_v2259.CODEC,
                Versions.steps(1001, 2259).orElseThrow(), message -> System.out.println("  WARN " + message));
        var chat = new ChatPacket();
        chat.setSignedChat(new ChatPacket.SignedChat("k", "s", "m", "hello", "hello", "Steve", "sig"));
        chat.setRoomId("room");
        var out = session.clientbound(encoded(chat), ByteBufAllocator.DEFAULT);
        check(Bedrock_v1001.CODEC, "ChatPacket converted to TextPacket", out.size() == 1);
        var buf = out.get(0).getPacketBuffer().retainedSlice();
        VarInts.readUnsignedInt(buf);
        var helper = Bedrock_v1001.CODEC.createHelper();
        helper.setEncodingSettings(EncodingSettings.UNLIMITED);
        var text = (TextPacket) Bedrock_v1001.CODEC.tryDecode(helper, buf, out.get(0).getPacketId());
        buf.release();
        out.forEach(BedrockPacketWrapper::release);
        check(Bedrock_v1001.CODEC, "ChatPacket text content preserved",
                text.getType() == TextPacket.Type.CHAT && "Steve".equals(text.getSourceName()) && "hello".equals(text.getMessage()));
    }

    static void rejectWithoutHashedIds() {
        var reasons = new ArrayList<String>();
        var session = new TranslationSession(Bedrock_v671.CODEC, Bedrock_v2259.CODEC,
                Versions.steps(671, 2259).orElseThrow(), message -> {}, reasons::add);
        var out = session.clientbound(encoded(fill(new StartGamePacket())), ByteBufAllocator.DEFAULT);
        check(Bedrock_v671.CODEC, "reject without hashed IDs", out.isEmpty() && reasons.size() == 1);
    }

    /** One-block palette: server air hash -> runtime ID for the 1.19.0 client. */
    static void chunkRemap() {
        int air = (int) 3690217760L;
        var mapping = BlockMapping.forProtocol(527);
        var data = ByteBufAllocator.DEFAULT.buffer();
        data.writeByte(9).writeByte(1).writeByte(-4).writeByte(1);
        VarInts.writeInt(data, air);
        data.writeByte(77); // The trailing data (biomes) must remain.
        var out = ChunkRewriter.rewrite(data, 1, mapping);
        out.skipBytes(4);
        int id = VarInts.readInt(out);
        check(Bedrock_v527.CODEC, "chunk air -> " + id, id == mapping.toClient(air) && id >= 0 && id < 9000
                && mapping.toServer(id) == air && out.readByte() == 77 && !out.isReadable());
        data.release();
        out.release();
    }

    static void chunkBiomeRemap() {
        var biomes = io.github.chernegasergiy.versionbridge.content.KnownBiomeIds.load(527);
        check(Bedrock_v527.CODEC, "biome-ids table loaded for 527", biomes != null && biomes.contains(1) && !biomes.contains(193));
        if (biomes == null) return;
        var data = ByteBufAllocator.DEFAULT.buffer();
        // Section 0: 0-bit single biome (193 = pale_garden, unknown in 1.19.0 -> plains=1)
        data.writeByte(0);
        VarInts.writeInt(data, 193);
        // Section 1: 2-bit palette (256 words = 1024 bytes) with [1, 193] -> [1, 1]
        data.writeByte((2 << 1) | 1);
        data.writeZero((4096 + 15) / 16 * 4);
        VarInts.writeInt(data, 2);
        VarInts.writeInt(data, 1);
        VarInts.writeInt(data, 193);
        // Sections 2..23: copy previous section
        for (int i = 2; i < 24; i++) {
            data.writeByte(0xFF);
        }
        data.writeByte(77); // trailing bytes (e.g. block entities)
        var out = ChunkRewriter.rewriteChunk(data, 0, 0, null, biomes);
        int header0 = out.readUnsignedByte();
        int b0 = VarInts.readInt(out);
        int header1 = out.readUnsignedByte();
        out.skipBytes((4096 + 15) / 16 * 4);
        int size1 = VarInts.readInt(out);
        int p0 = VarInts.readInt(out);
        int p1 = VarInts.readInt(out);
        int copies = 0;
        for (int i = 2; i < 24; i++) {
            if (out.readUnsignedByte() == 0xFF) copies++;
        }
        int trailing = out.readByte();
        check(Bedrock_v527.CODEC, "3D chunk biomes remapped",
                header0 == 0 && b0 == 1 && header1 == ((2 << 1) | 1) && size1 == 2
                        && p0 == 1 && p1 == 1 && copies == 22 && trailing == 77 && !out.isReadable());
        data.release();
        out.release();
    }

    static void chunkLegacySignRemap() {
        var data = ByteBufAllocator.DEFAULT.buffer();
        // 24 biome sections (0-bit plains=1 + 23 copy sections) + borderBlocks=0 + 2 network NBTs
        data.writeByte(0);
        VarInts.writeInt(data, 1);
        for (int i = 1; i < 24; i++) {
            data.writeByte(0xFF);
        }
        data.writeByte(0); // borderBlocks
        var sign = NbtMap.builder()
                .putString("id", "Sign")
                .putCompound("FrontText", NbtMap.builder()
                        .putString("Text", "Chunk sign")
                        .putInt("SignTextColor", -1)
                        .putBoolean("IgnoreLighting", true)
                        .build())
                .build();
        var chest = NbtMap.builder().putString("id", "Chest").build();
        try (var writer = org.cloudburstmc.nbt.NbtUtils.createNetworkWriter(new io.netty.buffer.ByteBufOutputStream(data))) {
            writer.writeTag(sign);
            writer.writeTag(chest);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        var out = ChunkRewriter.rewriteChunk(data, 0, 0, null,
                io.github.chernegasergiy.versionbridge.content.KnownBiomeIds.load(527), true);
        out.skipBytes(25); // 24 biome sections (section 0 = 2 bytes + 23 copy bytes)
        int borders = out.readUnsignedByte();
        NbtMap readSign;
        NbtMap readChest;
        try (var reader = org.cloudburstmc.nbt.NbtUtils.createNetworkReader(new io.netty.buffer.ByteBufInputStream(out))) {
            readSign = (NbtMap) reader.readTag();
            readChest = (NbtMap) reader.readTag();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        check(Bedrock_v527.CODEC, "chunk legacy sign NBT converted",
                borders == 0
                        && "Chunk sign".equals(readSign.getString("Text"))
                        && readSign.getInt("SignTextColor") == -1
                        && readSign.getBoolean("IgnoreLighting")
                        && "Chest".equals(readChest.getString("id"))
                        && !out.isReadable());
        data.release();
        out.release();
    }

    static void chunkDowngradeV9ToV8() {
        int air = (int) 3690217760L;
        var mapping = BlockMapping.forProtocol(475);
        var data = ByteBufAllocator.DEFAULT.buffer();
        // v9 subchunk: version=9, storages=1, yIndex=-4, 0-bit air hash + trailing byte 77
        data.writeByte(9).writeByte(1).writeByte(-4).writeByte(1);
        VarInts.writeInt(data, air);
        data.writeByte(77);
        var out = ChunkRewriter.rewriteChunk(data, 1, 0, mapping, null, false, true);
        int version = out.readUnsignedByte();
        int storages = out.readUnsignedByte();
        int header = out.readUnsignedByte();
        int id = VarInts.readInt(out);
        check(Bedrock_v475.CODEC, "v9 downgraded to v8 without yIndex",
                version == 8 && storages == 1 && header == 1
                        && id == mapping.toClient(air) && out.readByte() == 77 && !out.isReadable());
        data.release();
        out.release();
    }

    static void rawPassthrough() {
        // 1. Before StartGame is written (671 -> 2259), passthrough packets must NOT overtake held StartGame.
        try (var session = new TranslationSession(Bedrock_v671.CODEC, Bedrock_v2259.CODEC,
                Versions.defaults().path(671, 2259).orElseThrow(), message -> System.out.println("  WARN " + message))) {
            var start = fill(new StartGamePacket());
            start.setBlockNetworkIdsHashed(true);
            var startWire = encoded(start);
            try {
                check(Bedrock_v671.CODEC, "passthrough off before StartGame",
                        !canPassthroughReflect(session, Bedrock_v2259.CODEC.getPacketDefinition(SetTimePacket.class).getId(), true));
                var held = session.clientbound(startWire, ByteBufAllocator.DEFAULT);
                check(Bedrock_v671.CODEC, "StartGame held before SetTime", held.isEmpty());
                held.forEach(BedrockPacketWrapper::release);
            } finally {
                startWire.release();
            }

            var time = new SetTimePacket();
            time.setTime(12345);
            var timeWire = encoded(time);
            try {
                var timeHeld = session.clientbound(timeWire, ByteBufAllocator.DEFAULT);
                check(Bedrock_v671.CODEC, "SetTime held while StartGame pending", timeHeld.isEmpty());
                timeHeld.forEach(BedrockPacketWrapper::release);
            } finally {
                timeWire.release();
            }

            var items = new ItemComponentPacket();
            items.getItems().add(new SimpleItemDefinition("minecraft:stone", 1, ItemVersion.LEGACY, false, NbtMap.EMPTY));
            var itemsWire = encoded(items);
            List<BedrockPacketWrapper> released;
            try {
                released = session.clientbound(itemsWire, ByteBufAllocator.DEFAULT);
            } finally {
                itemsWire.release();
            }
            try {
                check(Bedrock_v671.CODEC, "StartGame released before held SetTime",
                        released.size() == 3
                                && released.get(0).getPacketId() == Bedrock_v671.CODEC.getPacketDefinition(StartGamePacket.class).getId()
                                && released.get(2).getPacketId() == Bedrock_v671.CODEC.getPacketDefinition(SetTimePacket.class).getId());
                check(Bedrock_v671.CODEC, "passthrough active after StartGame",
                        canPassthroughReflect(session, Bedrock_v2259.CODEC.getPacketDefinition(SetTimePacket.class).getId(), true));
            } finally {
                released.forEach(BedrockPacketWrapper::release);
            }
        }

        // 2. 475 -> 2259: SetTime/NetworkStackLatency passthrough raw; NetworkChunkPublisherUpdate/MovePlayer do NOT.
        try (var session = new TranslationSession(Bedrock_v475.CODEC, Bedrock_v2259.CODEC,
                Versions.steps(475, 2259).orElseThrow(), message -> System.out.println("  WARN " + message))) {
            primeStartGame(session);
            int timeId = Bedrock_v2259.CODEC.getPacketDefinition(SetTimePacket.class).getId();
            int latencyId = Bedrock_v2259.CODEC.getPacketDefinition(NetworkStackLatencyPacket.class).getId();
            int pubId = Bedrock_v2259.CODEC.getPacketDefinition(NetworkChunkPublisherUpdatePacket.class).getId();
            int moveId = Bedrock_v2259.CODEC.getPacketDefinition(MovePlayerPacket.class).getId();

            check(Bedrock_v475.CODEC, "SetTime passthrough enabled", canPassthroughReflect(session, timeId, true));
            check(Bedrock_v475.CODEC, "NetworkStackLatency S->C passthrough enabled", canPassthroughReflect(session, latencyId, true));
            check(Bedrock_v475.CODEC, "NetworkStackLatency C->S passthrough enabled", canPassthroughReflect(session, latencyId, false));
            check(Bedrock_v475.CODEC, "NetworkChunkPublisherUpdate passthrough disabled (v313!=v544)", !canPassthroughReflect(session, pubId, true));
            check(Bedrock_v475.CODEC, "MovePlayer passthrough disabled (v419!=v2168)", !canPassthroughReflect(session, moveId, true));

            var time = new SetTimePacket();
            time.setTime(6789);
            assertRawBytesMatch(Bedrock_v475.CODEC, session, time, true, "SetTime raw bytes match");

            var pub = new NetworkChunkPublisherUpdatePacket();
            pub.setPosition(Vector3i.from(16, 64, -32));
            pub.setRadius(64);
            var pubWire = encoded(pub);
            List<BedrockPacketWrapper> pubOut;
            try {
                pubOut = session.clientbound(pubWire, ByteBufAllocator.DEFAULT);
            } finally {
                pubWire.release();
            }
            try {
                check(Bedrock_v475.CODEC, "NetworkChunkPublisherUpdate translated cleanly", pubOut.size() == 1);
                var decoded = (NetworkChunkPublisherUpdatePacket) decode(Bedrock_v475.CODEC, pubOut.get(0));
                check(Bedrock_v475.CODEC, "NetworkChunkPublisherUpdate payload intact",
                        decoded.getPosition().equals(pub.getPosition()) && decoded.getRadius() == 64);
            } finally {
                pubOut.forEach(BedrockPacketWrapper::release);
            }

            var move = fill(new MovePlayerPacket());
            move.setPosition(Vector3f.from(1.5f, 70.0f, -2.5f));
            move.setRotation(Vector3f.from(10.0f, 20.0f, 30.0f));
            move.setMode(MovePlayerPacket.Mode.NORMAL);
            var moveWire = encoded(move);
            List<BedrockPacketWrapper> moveOut;
            try {
                moveOut = session.clientbound(moveWire, ByteBufAllocator.DEFAULT);
            } finally {
                moveWire.release();
            }
            try {
                check(Bedrock_v475.CODEC, "MovePlayer translated cleanly", moveOut.size() == 1);
                var decoded = (MovePlayerPacket) decode(Bedrock_v475.CODEC, moveOut.get(0));
                check(Bedrock_v475.CODEC, "MovePlayer payload intact", decoded.getPosition().equals(move.getPosition()));
            } finally {
                moveOut.forEach(BedrockPacketWrapper::release);
            }
        }

        // 3. 2168 -> 2259: MovePlayer (v2168==v2168) and NetworkChunkPublisherUpdate (v544==v544) passthrough raw.
        try (var session = new TranslationSession(Bedrock_v2168.CODEC, Bedrock_v2259.CODEC,
                Versions.steps(2168, 2259).orElseThrow(), message -> System.out.println("  WARN " + message))) {
            primeStartGame(session);
            int pubId = Bedrock_v2259.CODEC.getPacketDefinition(NetworkChunkPublisherUpdatePacket.class).getId();
            int moveId = Bedrock_v2259.CODEC.getPacketDefinition(MovePlayerPacket.class).getId();
            check(Bedrock_v2168.CODEC, "NetworkChunkPublisherUpdate passthrough enabled (v544==v544)", canPassthroughReflect(session, pubId, true));
            check(Bedrock_v2168.CODEC, "MovePlayer S->C passthrough enabled (v2168==v2168)", canPassthroughReflect(session, moveId, true));
            check(Bedrock_v2168.CODEC, "MovePlayer C->S passthrough enabled (v2168==v2168)", canPassthroughReflect(session, moveId, false));

            var pub = new NetworkChunkPublisherUpdatePacket();
            pub.setPosition(Vector3i.from(32, 64, 48));
            pub.setRadius(96);
            assertRawBytesMatch(Bedrock_v2168.CODEC, session, pub, true, "NetworkChunkPublisherUpdate raw bytes match");

            var move = fill(new MovePlayerPacket());
            move.setPosition(Vector3f.from(4.0f, 80.0f, 5.0f));
            move.setRotation(Vector3f.from(1.0f, 2.0f, 3.0f));
            move.setMode(MovePlayerPacket.Mode.NORMAL);
            assertRawBytesMatch(Bedrock_v2168.CODEC, session, move, true, "MovePlayer raw bytes match");
        }
    }

    private static void primeStartGame(TranslationSession session) {
        var start = fill(new StartGamePacket());
        start.setBlockNetworkIdsHashed(true);
        var startWire = encoded(start);
        try {
            session.clientbound(startWire, ByteBufAllocator.DEFAULT).forEach(BedrockPacketWrapper::release);
        } finally {
            startWire.release();
        }
        var items = new ItemComponentPacket();
        items.getItems().add(new SimpleItemDefinition("minecraft:stone", 1, ItemVersion.LEGACY, false, NbtMap.EMPTY));
        var itemsWire = encoded(items);
        try {
            session.clientbound(itemsWire, ByteBufAllocator.DEFAULT).forEach(BedrockPacketWrapper::release);
        } finally {
            itemsWire.release();
        }
    }

    private static boolean canPassthroughReflect(TranslationSession session, int packetId, boolean toClient) {
        try {
            var m = TranslationSession.class.getDeclaredMethod("canPassthrough", int.class, boolean.class);
            m.setAccessible(true);
            return (boolean) m.invoke(session, packetId, toClient);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void assertRawBytesMatch(BedrockCodec clientCodec, TranslationSession session,
                                            BedrockPacket packet, boolean toClient, String name) {
        var wire = encoded(packet);
        List<BedrockPacketWrapper> out;
        try {
            out = toClient ? session.clientbound(wire, ByteBufAllocator.DEFAULT)
                    : session.serverbound(wire, ByteBufAllocator.DEFAULT);
            try {
                boolean match = out.size() == 1
                        && io.netty.buffer.ByteBufUtil.equals(wire.getPacketBuffer(), out.get(0).getPacketBuffer());
                check(clientCodec, name, match);
                var decoded = decode(clientCodec, out.get(0));
                check(clientCodec, name + " decodes", packet.getClass().isInstance(decoded));
            } finally {
                out.forEach(BedrockPacketWrapper::release);
            }
        } finally {
            wire.release();
        }
    }

    @SuppressWarnings("deprecation")
    static void consumablesSoundsAndSkins() {
        List<String> warnings = new ArrayList<>();
        final int serverPotionId = 901;
        final int meta = 5;
        try (var session = new TranslationSession(Bedrock_v582.CODEC, Bedrock_v2259.CODEC,
                Versions.steps(582, 2259).orElseThrow(), warnings::add)) {
            var start = fill(new StartGamePacket());
            start.setBlockNetworkIdsHashed(true);
            var startWire = encoded(start);
            try {
                session.clientbound(startWire, ByteBufAllocator.DEFAULT).forEach(BedrockPacketWrapper::release);
            } finally {
                startWire.release();
            }
            var items = new ItemComponentPacket();
            items.getItems().add(new SimpleItemDefinition("minecraft:potion", serverPotionId, ItemVersion.LEGACY, false, NbtMap.EMPTY));
            items.getItems().add(new SimpleItemDefinition("minecraft:paper", 902, ItemVersion.LEGACY, false, NbtMap.EMPTY));
            items.getItems().add(new SimpleItemDefinition("minecraft:apple", 903, ItemVersion.LEGACY, false, NbtMap.EMPTY));
            items.getItems().add(new SimpleItemDefinition("minecraft:mace", 904, ItemVersion.LEGACY, false, NbtMap.EMPTY));
            var itemsWire = encoded(items);
            int clientPotionId = -1;
            List<org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition> clientItemDefs;
            List<BedrockPacketWrapper> startupOut;
            try {
                startupOut = session.clientbound(itemsWire, ByteBufAllocator.DEFAULT);
            } finally {
                itemsWire.release();
            }
            try {
                var decodedStart = (StartGamePacket) decode(Bedrock_v582.CODEC, startupOut.get(0));
                clientItemDefs = new ArrayList<>(decodedStart.getItemDefinitions());
                for (var def : clientItemDefs) {
                    if ("minecraft:potion".equals(def.getIdentifier())) {
                        clientPotionId = def.getRuntimeId();
                        break;
                    }
                }
            } finally {
                startupOut.forEach(BedrockPacketWrapper::release);
            }
            check(Bedrock_v582.CODEC, "potion mapped to distinct client runtime ID",
                    clientPotionId != -1 && clientPotionId != serverPotionId);

            // 1. EntityEventPacket EATING_ITEM S->C
            var eat = new EntityEventPacket();
            eat.setRuntimeEntityId(1);
            eat.setType(org.cloudburstmc.protocol.bedrock.data.entity.EntityEventType.EATING_ITEM);
            eat.setData((serverPotionId << 16) | meta);
            var eatWire = encoded(eat);
            try {
                var out = session.clientbound(eatWire, ByteBufAllocator.DEFAULT);
                try {
                    check(Bedrock_v582.CODEC, "EATING_ITEM S->C emitted", out.size() == 1);
                    var decoded = (EntityEventPacket) decode(Bedrock_v582.CODEC, out.get(0));
                    check(Bedrock_v582.CODEC, "EATING_ITEM S->C remaps potion ID",
                            decoded.getData() == ((clientPotionId << 16) | meta));
                } finally {
                    out.forEach(BedrockPacketWrapper::release);
                }
            } finally {
                eatWire.release();
            }

            // 2. EntityEventPacket EATING_ITEM C->S
            var eatC2S = new EntityEventPacket();
            eatC2S.setRuntimeEntityId(1);
            eatC2S.setType(org.cloudburstmc.protocol.bedrock.data.entity.EntityEventType.EATING_ITEM);
            eatC2S.setData((clientPotionId << 16) | meta);
            var eatC2SWire = encodedWith(Bedrock_v582.CODEC, eatC2S);
            try {
                var out = session.serverbound(eatC2SWire, ByteBufAllocator.DEFAULT);
                try {
                    check(Bedrock_v582.CODEC, "EATING_ITEM C->S emitted", out.size() == 1);
                    var decoded = (EntityEventPacket) decodeWith(Bedrock_v2259.CODEC, out.get(0), PacketRecipient.SERVER);
                    check(Bedrock_v582.CODEC, "EATING_ITEM C->S remaps potion ID back",
                            decoded.getData() == ((serverPotionId << 16) | meta));
                } finally {
                    out.forEach(BedrockPacketWrapper::release);
                }
            } finally {
                eatC2SWire.release();
            }

            // 3. LevelEventPacket ICON_CRACK S->C
            var crack = new LevelEventPacket();
            crack.setType(ParticleType.ICON_CRACK);
            crack.setPosition(Vector3f.ZERO);
            crack.setData((serverPotionId << 16) | meta);
            var crackWire = encoded(crack);
            try {
                var out = session.clientbound(crackWire, ByteBufAllocator.DEFAULT);
                try {
                    check(Bedrock_v582.CODEC, "ICON_CRACK S->C emitted", out.size() == 1);
                    var decoded = (LevelEventPacket) decode(Bedrock_v582.CODEC, out.get(0));
                    check(Bedrock_v582.CODEC, "ICON_CRACK S->C remaps potion ID",
                            decoded.getData() == ((clientPotionId << 16) | meta));
                } finally {
                    out.forEach(BedrockPacketWrapper::release);
                }
            } finally {
                crackWire.release();
            }

            // 4. SoundEvent.BOTTLE_EMPTY and CONVERT_TO_FROSTBITE drop cleanly; WIND_CHARGE_BURST falls back to EXPLODE
            warnings.clear();
            var bottle = new LevelSoundEventPacket();
            bottle.setSound(SoundEvent.BOTTLE_EMPTY);
            bottle.setPosition(Vector3f.ZERO);
            bottle.setExtraData(-1);
            bottle.setIdentifier(":");
            var bottleWire = encoded(bottle);
            try {
                var out = session.clientbound(bottleWire, ByteBufAllocator.DEFAULT);
                try {
                    check(Bedrock_v582.CODEC, "BOTTLE_EMPTY dropped cleanly", out.isEmpty());
                } finally {
                    out.forEach(BedrockPacketWrapper::release);
                }
            } finally {
                bottleWire.release();
            }

            var windBurst = new LevelSoundEventPacket();
            windBurst.setSound(SoundEvent.WIND_CHARGE_BURST);
            windBurst.setPosition(Vector3f.ZERO);
            windBurst.setExtraData(-1);
            windBurst.setIdentifier(":");
            var windBurstWire = encoded(windBurst);
            try {
                var out = session.clientbound(windBurstWire, ByteBufAllocator.DEFAULT);
                try {
                    check(Bedrock_v582.CODEC, "WIND_CHARGE_BURST remapped cleanly", out.size() == 1);
                    var decoded = (LevelSoundEventPacket) decode(Bedrock_v582.CODEC, out.get(0));
                    check(Bedrock_v582.CODEC, "WIND_CHARGE_BURST -> EXPLODE",
                            decoded.getSound() == SoundEvent.EXPLODE);
                } finally {
                    out.forEach(BedrockPacketWrapper::release);
                }
            } finally {
                windBurstWire.release();
            }

            var unsupported = new LevelSoundEventPacket();
            unsupported.setSound(SoundEvent.CONVERT_TO_FROSTBITE);
            unsupported.setPosition(Vector3f.ZERO);
            unsupported.setExtraData(-1);
            unsupported.setIdentifier(":");
            var unsupportedWire = encoded(unsupported);
            try {
                var out = session.clientbound(unsupportedWire, ByteBufAllocator.DEFAULT);
                try {
                    check(Bedrock_v582.CODEC, "CONVERT_TO_FROSTBITE dropped cleanly", out.isEmpty());
                } finally {
                    out.forEach(BedrockPacketWrapper::release);
                }
            } finally {
                unsupportedWire.release();
            }
            check(Bedrock_v582.CODEC, "sound sanitization emitted zero warnings", warnings.isEmpty());

            // 5. PlayerListPacket skin trusted flag and geometryDataEngineVersion normalization
            var list = new PlayerListPacket();
            var entry = new PlayerListPacket.Entry(new UUID(1, 2));
            entry.setAction(PlayerListPacket.Action.ADD);
            entry.setEntityId(42);
            entry.setName("VitalikBee11");
            entry.setXuid("123");
            entry.setPlatformChatId("");
            entry.setBuildPlatform(BuildPlatform.GOOGLE);
            entry.setColor(java.awt.Color.WHITE);
            entry.setSkin(org.cloudburstmc.protocol.bedrock.data.skin.SerializedSkin.builder()
                    .skinId("skin1")
                    .playFabId("pf1")
                    .skinResourcePatch("{\"geometry\":{\"default\":\"geometry.humanoid.custom\"}}")
                    .skinData(org.cloudburstmc.protocol.bedrock.data.skin.ImageData.of(64, 64, new byte[64 * 64 * 4]))
                    .capeData(org.cloudburstmc.protocol.bedrock.data.skin.ImageData.EMPTY)
                    .geometryData("{}")
                    .geometryDataEngineVersion("1.26.70")
                    .animationData("")
                    .trusted(true)
                    .armSize("wide")
                    .color(java.awt.Color.WHITE)
                    .build());
            list.getEntries().add(entry);
            var listWire = encoded(list);
            try {
                var out = session.clientbound(listWire, ByteBufAllocator.DEFAULT);
                try {
                    check(Bedrock_v582.CODEC, "PlayerList skin packet emitted", out.size() == 1);
                    var decoded = (PlayerListPacket) decode(Bedrock_v582.CODEC, out.get(0));
                    var de = decoded.getEntries().get(0);
                    check(Bedrock_v582.CODEC, "PlayerList entry trustedSkin copied from skin",
                            de.isTrustedSkin());
                    check(Bedrock_v582.CODEC, "PlayerList geometryDataEngineVersion downgraded to 1.16.0",
                            "1.16.0".equals(de.getSkin().getGeometryDataEngineVersion()));
                    check(Bedrock_v582.CODEC, "PlayerList empty-object geometryData normalized to null",
                            "null".equals(de.getSkin().getGeometryData()));
                } finally {
                    out.forEach(BedrockPacketWrapper::release);
                }
            } finally {
                listWire.release();
            }

            // 6. Unknown inventory-tracked item replaced with minecraft:paper placeholder preserving netId/count
            var maceDef = new SimpleItemDefinition("minecraft:mace", 904, ItemVersion.LEGACY, false, NbtMap.EMPTY);
            var appleDef = new SimpleItemDefinition("minecraft:apple", 903, ItemVersion.LEGACY, false, NbtMap.EMPTY);
            var invContent = new InventoryContentPacket();
            invContent.setContainerId(1);
            invContent.getContents().add(ItemData.builder()
                    .definition(maceDef).damage(0).count(12).usingNetId(true).netId(7).build());
            invContent.getContents().add(ItemData.builder()
                    .definition(appleDef).damage(0).count(3).usingNetId(true).netId(8).build());
            invContent.getContents().add(ItemData.AIR);
            invContent.setContainerNameData(new org.cloudburstmc.protocol.bedrock.data.inventory.FullContainerName(
                    org.cloudburstmc.protocol.bedrock.data.inventory.ContainerSlotType.HOTBAR, null));
            invContent.setStorageItem(ItemData.AIR);
            var invWire = encoded(invContent);
            try {
                var out = session.clientbound(invWire, ByteBufAllocator.DEFAULT);
                try {
                    check(Bedrock_v582.CODEC, "InventoryContent emitted", out.size() == 1);
                    var itemRegistryBuilder = org.cloudburstmc.protocol.common.SimpleDefinitionRegistry.<org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition>builder();
                    for (var def : clientItemDefs) itemRegistryBuilder.add(def);
                    var clientHelper = Bedrock_v582.CODEC.createHelper();
                    clientHelper.setEncodingSettings(EncodingSettings.UNLIMITED);
                    clientHelper.setItemDefinitions(itemRegistryBuilder.build());
                    clientHelper.setBlockDefinitions(org.cloudburstmc.protocol.common.SimpleDefinitionRegistry.<org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition>builder().build());
                    var invBuf = out.get(0).getPacketBuffer().retainedSlice();
                    InventoryContentPacket decoded;
                    try {
                        VarInts.readUnsignedInt(invBuf);
                        decoded = (InventoryContentPacket) Bedrock_v582.CODEC.tryDecode(
                                clientHelper, invBuf, out.get(0).getPacketId(), PacketRecipient.CLIENT);
                    } finally {
                        invBuf.release();
                    }
                    var slot0 = decoded.getContents().get(0);
                    var slot1 = decoded.getContents().get(1);
                    var slot2 = decoded.getContents().get(2);
                    check(Bedrock_v582.CODEC, "unknown slot becomes minecraft:paper",
                            "minecraft:paper".equals(slot0.getDefinition().getIdentifier()));
                    check(Bedrock_v582.CODEC, "unknown slot preserves count=12",
                            slot0.getCount() == 12);
                    check(Bedrock_v582.CODEC, "unknown slot preserves usingNetId and netId=7",
                            slot0.isUsingNetId() && slot0.getNetId() == 7);
                    check(Bedrock_v582.CODEC, "unknown slot clears blockDefinition",
                            slot0.getBlockDefinition() == null || slot0.getBlockDefinition().getRuntimeId() == 0);
                    check(Bedrock_v582.CODEC, "unknown slot labels original identifier",
                            slot0.getTag() != null && "§r§7minecraft:mace".equals(
                                    slot0.getTag().getCompound("display", NbtMap.EMPTY).getString("Name")));
                    check(Bedrock_v582.CODEC, "known slot keeps minecraft:apple with count=3 netId=8",
                            "minecraft:apple".equals(slot1.getDefinition().getIdentifier())
                                    && slot1.getCount() == 3 && slot1.isUsingNetId() && slot1.getNetId() == 8);
                    check(Bedrock_v582.CODEC, "empty slot stays AIR",
                            slot2.getDefinition() == null || slot2.getDefinition().getRuntimeId() == 0);
                } finally {
                    out.forEach(BedrockPacketWrapper::release);
                }
            } finally {
                invWire.release();
            }

            // Non-netId unknown dropped item still dropped cleanly
            var dropped = new AddItemEntityPacket();
            dropped.setUniqueEntityId(100);
            dropped.setRuntimeEntityId(100);
            dropped.setItemInHand(ItemData.builder()
                    .definition(maceDef).damage(0).count(1).usingNetId(false).netId(0).build());
            dropped.setPosition(Vector3f.ZERO);
            dropped.setMotion(Vector3f.ZERO);
            var droppedWire = encoded(dropped);
            try {
                var out = session.clientbound(droppedWire, ByteBufAllocator.DEFAULT);
                try {
                    check(Bedrock_v582.CODEC, "unknown non-netId dropped item still dropped", out.isEmpty());
                } finally {
                    out.forEach(BedrockPacketWrapper::release);
                }
            } finally {
                droppedWire.release();
            }
        }
    }

    private static BedrockPacketWrapper encodedWith(BedrockCodec codec, BedrockPacket packet) {
        var helper = codec.createHelper();
        helper.setEncodingSettings(EncodingSettings.UNLIMITED);
        var buf = ByteBufAllocator.DEFAULT.buffer();
        try {
            int id = codec.getPacketDefinition(packet.getClass()).getId();
            VarInts.writeUnsignedInt(buf, id);
            codec.tryEncode(helper, buf, packet);
            return BedrockPacketWrapper.create(id, 0, 0, null, buf);
        } catch (Throwable t) {
            buf.release();
            throw t;
        }
    }

    private static BedrockPacket decodeWith(BedrockCodec codec, BedrockPacketWrapper wrapper, PacketRecipient recipient) {
        var buf = wrapper.getPacketBuffer().retainedSlice();
        try {
            VarInts.readUnsignedInt(buf);
            var helper = codec.createHelper();
            helper.setEncodingSettings(EncodingSettings.UNLIMITED);
            return codec.tryDecode(helper, buf, wrapper.getPacketId(), recipient);
        } finally {
            buf.release();
        }
    }

    private static BedrockPacket decode(BedrockCodec codec, BedrockPacketWrapper wrapper) {
        var buf = wrapper.getPacketBuffer().retainedSlice();
        try {
            VarInts.readUnsignedInt(buf);
            var helper = codec.createHelper();
            helper.setEncodingSettings(EncodingSettings.UNLIMITED);
            return codec.tryDecode(helper, buf, wrapper.getPacketId(), PacketRecipient.CLIENT);
        } finally {
            buf.release();
        }
    }

    static BedrockPacketWrapper encoded(BedrockPacket packet) {
        var helper = Bedrock_v2259.CODEC.createHelper();
        var buf = ByteBufAllocator.DEFAULT.buffer();
        int id = Bedrock_v2259.CODEC.getPacketDefinition(packet.getClass()).getId();
        VarInts.writeUnsignedInt(buf, id);
        Bedrock_v2259.CODEC.tryEncode(helper, buf, packet);
        return BedrockPacketWrapper.create(id, 0, 0, null, buf);
    }

    /** Fills empty fields with default values. */
    static <T> T fill(T object) {
        try {
            for (var field : object.getClass().getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                if (field.get(object) != null) continue;
                Class<?> type = field.getType();
                if (type.isEnum()) field.set(object, type.getEnumConstants()[0]);
                else if (type == String.class || type == CharSequence.class) field.set(object, "");
                else if (type == UUID.class) field.set(object, new UUID(0, 0));
                else if (type == Vector3f.class) field.set(object, Vector3f.ZERO);
                else if (type == Vector3i.class) field.set(object, Vector3i.ZERO);
                else if (type == Vector2f.class) field.set(object, Vector2f.ZERO);
                else if (type == NbtMap.class) field.set(object, NbtMap.EMPTY);
                else if (type == org.cloudburstmc.protocol.common.util.OptionalBoolean.class) field.set(object, org.cloudburstmc.protocol.common.util.OptionalBoolean.empty());
                else if (type == OptionalInt.class) field.set(object, OptionalInt.empty());
                else if (type == Optional.class) field.set(object, Optional.empty());
            }
            return object;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** A wrapper without a buffer, like packets created by the proxy itself. */
    static BedrockPacketWrapper wrap(BedrockPacket packet) {
        return BedrockPacketWrapper.create(0, 0, 0, packet, null);
    }

    static void check(BedrockCodec codec, String name, boolean ok) {
        System.out.println((ok ? "OK   " : "FAIL ") + codec.getProtocolVersion() + " " + name);
        if (!ok) failures++;
    }
}
