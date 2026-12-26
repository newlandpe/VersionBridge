package io.github.chernegasergiy.versionbridge.waterdog;

import dev.waterdog.waterdogpe.network.protocol.ProtocolVersion;
import io.github.chernegasergiy.versionbridge.core.TranslationSession;
import io.github.chernegasergiy.versionbridge.core.Versions;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.util.ReferenceCountUtil;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.codec.BedrockPacketDefinition;
import org.cloudburstmc.protocol.bedrock.data.EncodingSettings;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleBlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerSlotType;
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerType;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemVersion;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.ItemStackRequest;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.ItemStackRequestSlotData;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.CraftCreativeAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.ItemStackRequestAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.PlaceAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.ContainerClosePacket;
import org.cloudburstmc.protocol.bedrock.packet.ContainerOpenPacket;
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket;
import org.cloudburstmc.protocol.bedrock.packet.ItemStackRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;
import org.cloudburstmc.protocol.bedrock.packet.SubChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.UnknownPacket;
import org.cloudburstmc.protocol.common.util.OptionalBoolean;
import org.cloudburstmc.protocol.common.util.VarInts;

/**
 * Automated wire round-trip scanner across all packets shared between representative
 * client codecs and server protocol 2259.
 */
public final class ProtocolAuditTest {
    private static final int[] PROTOCOLS = {
            475, 486, 503, 527, 554, 582, 589, 649, 671, 685, 712, 748, 766, 776, 786, 800, 1001, 2168, 2193, 2225
    };
    private static final Set<Class<? extends BedrockPacket>> SKIP = Set.of(
            UnknownPacket.class,
            LoginPacket.class,
            LevelChunkPacket.class,
            SubChunkPacket.class
    );

    public static void main(String[] args) {
        ProtocolVersion serverVersion = ProtocolVersion.MINECRAFT_PE_1_26_70;
        BedrockCodec serverCodec = serverVersion.getDefaultCodec();
        Map<String, List<String>> issues = new LinkedHashMap<>();
        Map<String, String> skippedSamples = new TreeMap<>();
        Map<String, Set<Integer>> autoFilled = new TreeMap<>();
        Set<String> onlyInServer = new TreeSet<>();
        Set<String> onlyInClient = new TreeSet<>();
        int checkedPairs = 0;
        int[] testedDirections = {0};

        for (int protocol : PROTOCOLS) {
            ProtocolVersion clientVersion = findVersion(protocol);
            BedrockCodec clientCodec = clientVersion.getDefaultCodec();
            List<String> warnings = new ArrayList<>();
            TranslationSession session = new TranslationSession(clientCodec, serverCodec,
                    Versions.steps(protocol, serverVersion.getProtocol()).orElseThrow(), warnings::add);

            // Seed hashed block mode so BlockRemapStep and ContentRemapStep are active (release held StartGame for <=766)
            StartGamePacket start = fill(new StartGamePacket());
            start.setBlockNetworkIdsHashed(true);
            session.clientbound(BedrockPacketWrapper.create(0, 0, 0, start, null), ByteBufAllocator.DEFAULT)
                    .forEach(BedrockPacketWrapper::release);
            if (protocol <= 766) {
                session.clientbound(BedrockPacketWrapper.create(0, 0, 0,
                        new org.cloudburstmc.protocol.bedrock.packet.ItemComponentPacket(), null),
                        ByteBufAllocator.DEFAULT).forEach(BedrockPacketWrapper::release);
            }

            // Verify real-world ContainerClose / InventoryTransaction / ItemStackRequest fixes first
            verifyLiveRegressions(protocol, clientCodec, serverCodec, session, issues);

            for (int id = 0; id < 512; id++) {
                BedrockPacketDefinition<? extends BedrockPacket> sDef = serverCodec.getPacketDefinition(id);
                if (sDef != null) {
                    Class<? extends BedrockPacket> sCls = sDef.getFactory().get().getClass();
                    if (sCls != UnknownPacket.class && clientCodec.getPacketDefinition(sCls) == null) {
                        onlyInServer.add(sCls.getSimpleName());
                    }
                }
                BedrockPacketDefinition<? extends BedrockPacket> cDef = clientCodec.getPacketDefinition(id);
                if (cDef == null) continue;
                BedrockPacket sample = cDef.getFactory().get();
                Class<? extends BedrockPacket> cls = sample.getClass();
                if (cls == UnknownPacket.class) continue;
                if (serverCodec.getPacketDefinition(cls) == null) {
                    onlyInClient.add(cls.getSimpleName());
                    continue;
                }
                if (SKIP.contains(cls)) continue;
                checkedPairs++;

                PacketRecipient recipient = cDef.getRecipient();
                if (recipient == PacketRecipient.SERVER || recipient == PacketRecipient.BOTH) {
                    auditDirection(protocol, cls, clientCodec, serverCodec, true, session, warnings, issues,
                            skippedSamples, autoFilled, testedDirections);
                }
                if (recipient == PacketRecipient.CLIENT || recipient == PacketRecipient.BOTH) {
                    auditDirection(protocol, cls, serverCodec, clientCodec, false, session, warnings, issues,
                            skippedSamples, autoFilled, testedDirections);
                }
            }
        }

        Set<String> skipManual = new TreeSet<>();
        for (Class<? extends BedrockPacket> cls : SKIP) {
            if (cls != UnknownPacket.class) {
                skipManual.add(cls.getSimpleName());
            }
        }
        System.out.println("ProtocolAuditTest: checked " + checkedPairs + " codec/packet pairs across "
                + PROTOCOLS.length + " protocols");
        System.out.println("ProtocolAuditTest: tested=" + testedDirections[0]
                + " directions, skippedSamples=" + skippedSamples.size()
                + " unique, autoFilled=" + autoFilled.size()
                + " unique, onlyIn2259=" + onlyInServer.size()
                + ", onlyInOlderClient=" + onlyInClient.size());
        System.out.println("SKIP_MANUAL (" + skipManual.size() + "): " + String.join(", ", skipManual));
        for (var entry : skippedSamples.entrySet()) {
            System.out.println("SKIPPED_SAMPLE " + entry.getKey() + ": " + entry.getValue());
        }
        for (var entry : autoFilled.entrySet()) {
            System.out.println("AUTO_FILLED " + entry.getKey() + ": " + entry.getValue());
        }
        System.out.println("ONLY_IN_2259 (" + onlyInServer.size() + "): " + String.join(", ", onlyInServer));
        System.out.println("ONLY_IN_OLDER_CLIENT (" + onlyInClient.size() + "): " + String.join(", ", onlyInClient));
        if (!issues.isEmpty()) {
            for (var entry : issues.entrySet()) {
                System.out.println("ISSUE " + entry.getKey() + " -> " + entry.getValue());
            }
            System.exit(1);
        }
        System.out.println("OK   ProtocolAuditTest: 0 issues");
    }

    private static void verifyLiveRegressions(int protocol, BedrockCodec clientCodec, BedrockCodec serverCodec,
                                              TranslationSession session, Map<String, List<String>> issues) {
        // ContainerOpen -> ContainerClose with null type (pre-685 clients never send ContainerType on close)
        ContainerOpenPacket open = new ContainerOpenPacket();
        open.setId((byte) 2);
        open.setType(ContainerType.INVENTORY);
        open.setBlockPosition(Vector3i.ZERO);
        open.setUniqueEntityId(-1);
        BedrockPacketWrapper openWire = encodePacket(serverCodec, open, PacketRecipient.CLIENT);
        try {
            session.clientbound(openWire, ByteBufAllocator.DEFAULT)
                    .forEach(BedrockPacketWrapper::release);
        } finally {
            openWire.release();
        }

        ContainerClosePacket close = new ContainerClosePacket();
        close.setId((byte) 2);
        close.setType(protocol < 685 ? null : ContainerType.INVENTORY);
        close.setServerInitiated(false);
        BedrockPacketWrapper closeWire = encodePacket(clientCodec, close, PacketRecipient.SERVER);
        List<BedrockPacketWrapper> closeOut;
        try {
            closeOut = session.serverbound(closeWire, ByteBufAllocator.DEFAULT);
        } finally {
            closeWire.release();
        }
        if (closeOut.size() != 1) {
            record(issues, "ContainerClosePacket C->S", protocol + " dropped");
        } else {
            ContainerClosePacket decoded = (ContainerClosePacket) decodePacket(serverCodec, closeOut.get(0), PacketRecipient.SERVER);
            if (decoded.getType() != ContainerType.INVENTORY) {
                record(issues, "ContainerClosePacket C->S", protocol + " wrong type=" + decoded.getType());
            }
            closeOut.forEach(BedrockPacketWrapper::release);
        }

        // InventoryTransactionPacket ITEM_USE (pre-712 lacks triggerType/predictedResult, pre-2225 lacks hand)
        InventoryTransactionPacket tx = new InventoryTransactionPacket();
        tx.setTransactionType(InventoryTransactionType.ITEM_USE);
        tx.setActionType(0);
        tx.setBlockPosition(Vector3i.from(3, 65, 4));
        tx.setBlockFace(1);
        tx.setHotbarSlot(0);
        tx.setItemInHand(ItemData.builder()
                .definition(new SimpleItemDefinition("minecraft:stone", 1, ItemVersion.LEGACY, false, NbtMap.EMPTY))
                .count(1)
                .blockDefinition(new SimpleBlockDefinition("minecraft:stone", 1, NbtMap.EMPTY))
                .build());
        tx.setPlayerPosition(Vector3f.from(3, 67, 3));
        tx.setClickPosition(Vector3f.from(0.5f, 1f, 0.5f));
        tx.setBlockDefinition(new SimpleBlockDefinition("minecraft:stone", 1, NbtMap.EMPTY));
        tx.setHeadPosition(null);
        tx.setTriggerType(protocol < 712 ? null
                : org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction.TriggerType.PLAYER_INPUT);
        tx.setClientInteractPrediction(protocol < 712 ? null
                : org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction.PredictedResult.SUCCESS);
        tx.setHand(protocol < 2193 ? null
                : org.cloudburstmc.protocol.bedrock.data.inventory.HandSlot.MAINHAND);
        BedrockPacketWrapper txWire = encodePacket(clientCodec, tx, PacketRecipient.SERVER);
        List<BedrockPacketWrapper> txOut;
        try {
            txOut = session.serverbound(txWire, ByteBufAllocator.DEFAULT);
        } finally {
            txWire.release();
        }
        if (txOut.size() != 1) {
            record(issues, "InventoryTransactionPacket(ITEM_USE) C->S", protocol + " dropped");
        } else {
            decodePacket(serverCodec, txOut.get(0), PacketRecipient.SERVER);
            txOut.forEach(BedrockPacketWrapper::release);
        }

        // ItemStackRequestPacket with CraftCreativeAction(numberOfRequestedCrafts=0) & PlaceAction(containerName=null)
        org.cloudburstmc.protocol.bedrock.data.inventory.FullContainerName srcName = protocol < 712 ? null
                : new org.cloudburstmc.protocol.bedrock.data.inventory.FullContainerName(ContainerSlotType.CREATED_OUTPUT, null);
        org.cloudburstmc.protocol.bedrock.data.inventory.FullContainerName dstName = protocol < 712 ? null
                : new org.cloudburstmc.protocol.bedrock.data.inventory.FullContainerName(ContainerSlotType.HOTBAR, null);
        ItemStackRequestPacket req = new ItemStackRequestPacket();
        req.getRequests().add(new ItemStackRequest(-15, new ItemStackRequestAction[]{
                new CraftCreativeAction(6, 0),
                new PlaceAction(1,
                        new ItemStackRequestSlotData(ContainerSlotType.CREATED_OUTPUT, 50, -15, srcName),
                        new ItemStackRequestSlotData(ContainerSlotType.HOTBAR, 0, 0, dstName))
        }, new String[0]));
        BedrockPacketWrapper reqWire = encodePacket(clientCodec, req, PacketRecipient.SERVER);
        List<BedrockPacketWrapper> reqOut;
        try {
            reqOut = session.serverbound(reqWire, ByteBufAllocator.DEFAULT);
        } finally {
            reqWire.release();
        }
        if (reqOut.size() != 1) {
            record(issues, "ItemStackRequestPacket(CraftCreative+Place) C->S", protocol + " dropped");
        } else {
            decodePacket(serverCodec, reqOut.get(0), PacketRecipient.SERVER);
            reqOut.forEach(BedrockPacketWrapper::release);
        }
    }

    private static void auditDirection(int protocol, Class<? extends BedrockPacket> cls,
                                       BedrockCodec srcCodec, BedrockCodec dstCodec, boolean c2s,
                                       TranslationSession session, List<String> warnings,
                                       Map<String, List<String>> issues,
                                       Map<String, String> skippedSamples,
                                       Map<String, Set<Integer>> autoFilled,
                                       int[] testedDirections) {
        String label = cls.getSimpleName() + (c2s ? " C->S" : " S->C");
        PacketRecipient srcRecipient = c2s ? PacketRecipient.SERVER : PacketRecipient.CLIENT;
        BedrockPacket packet = fill(srcCodec.getPacketDefinition(cls).getFactory().get());
        if (packet instanceof org.cloudburstmc.protocol.bedrock.packet.ResourcePackClientResponsePacket resp) {
            resp.setStatus(org.cloudburstmc.protocol.bedrock.packet.ResourcePackClientResponsePacket.Status.HAVE_ALL_PACKS);
        } else if (packet instanceof org.cloudburstmc.protocol.bedrock.packet.LevelEventGenericPacket generic) {
            generic.setType(org.cloudburstmc.protocol.bedrock.data.LevelEvent.PARTICLE_DESTROY_BLOCK);
            generic.setTag(NbtMap.EMPTY);
        } else if (packet instanceof org.cloudburstmc.protocol.bedrock.packet.LevelEventPacket levelEvent) {
            levelEvent.setType(org.cloudburstmc.protocol.bedrock.data.LevelEvent.PARTICLE_DESTROY_BLOCK);
            levelEvent.setData(1);
        }
        BedrockPacketWrapper wire;
        try {
            wire = encodePacket(srcCodec, packet, srcRecipient);
        } catch (Throwable e) {
            skippedSamples.putIfAbsent(label, shortReason(e));
            return;
        } finally {
            ReferenceCountUtil.release(packet);
        }
        testedDirections[0]++;
        int before = warnings.size();
        try {
            List<BedrockPacketWrapper> out = c2s
                    ? session.serverbound(wire, ByteBufAllocator.DEFAULT)
                    : session.clientbound(wire, ByteBufAllocator.DEFAULT);
            out.forEach(BedrockPacketWrapper::release);
        } catch (Throwable e) {
            record(issues, label, protocol + " threw " + e);
            return;
        } finally {
            wire.release();
        }
        for (int i = before; i < warnings.size(); i++) {
            String w = warnings.get(i);
            if (w.contains("Auto-filled null field(s)")) {
                autoFilled.computeIfAbsent(label, ignored -> new TreeSet<>()).add(protocol);
            }
            if (w.contains("Failed to encode") || w.contains("failed to translate")) {
                record(issues, label, protocol + ": " + w);
            }
        }
    }

    private static String shortReason(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        String msg = root.getMessage();
        String out = root.getClass().getSimpleName() + (msg == null || msg.isBlank() ? "" : ": " + msg);
        return out.length() > 120 ? out.substring(0, 120) + "..." : out;
    }

    private static BedrockCodecHelper newHelper(BedrockCodec codec) {
        BedrockCodecHelper helper = codec.createHelper();
        helper.setEncodingSettings(EncodingSettings.UNLIMITED);
        helper.setItemDefinitions(new org.cloudburstmc.protocol.common.DefinitionRegistry<>() {
            @Override
            public org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition getDefinition(int runtimeId) {
                return new SimpleItemDefinition("minecraft:stone", runtimeId, false);
            }

            @Override
            public org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition getDefinition(String identifier) {
                return new SimpleItemDefinition(identifier, 1, false);
            }

            @Override
            public boolean isRegistered(org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition definition) {
                return true;
            }
        });
        helper.setBlockDefinitions(new org.cloudburstmc.protocol.common.DefinitionRegistry<>() {
            @Override
            public org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition getDefinition(int runtimeId) {
                return new SimpleBlockDefinition("unknown", runtimeId, NbtMap.EMPTY);
            }

            @Override
            public boolean isRegistered(org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition definition) {
                return true;
            }
        });
        return helper;
    }

    private static BedrockPacketWrapper encodePacket(BedrockCodec codec, BedrockPacket packet, PacketRecipient recipient) {
        BedrockCodecHelper helper = newHelper(codec);
        int id = codec.getPacketDefinition(packet.getClass()).getId();
        ByteBuf buf = ByteBufAllocator.DEFAULT.buffer();
        try {
            VarInts.writeUnsignedInt(buf, id);
            codec.tryEncode(helper, buf, packet);
            return BedrockPacketWrapper.create(id, 0, 0, null, buf);
        } catch (Throwable e) {
            buf.release();
            throw e;
        }
    }

    private static BedrockPacket decodePacket(BedrockCodec codec, BedrockPacketWrapper wrapper, PacketRecipient recipient) {
        BedrockCodecHelper helper = newHelper(codec);
        ByteBuf buf = wrapper.getPacketBuffer().retainedSlice();
        try {
            VarInts.readUnsignedInt(buf);
            return codec.tryDecode(helper, buf, wrapper.getPacketId(), recipient);
        } finally {
            buf.release();
        }
    }

    private static void record(Map<String, List<String>> issues, String key, String detail) {
        issues.computeIfAbsent(key, ignored -> new ArrayList<>()).add(detail);
    }

    private static ProtocolVersion findVersion(int protocol) {
        for (ProtocolVersion v : ProtocolVersion.values()) {
            if (v.getProtocol() == protocol) return v;
        }
        throw new IllegalArgumentException("Unknown protocol " + protocol);
    }

    static <T> T fill(T object) {
        try {
            for (Class<?> c = object.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field field : c.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || Modifier.isFinal(field.getModifiers())) continue;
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
                    else if (type == ItemData.class) field.set(object, ItemData.AIR);
                    else if (type == OptionalBoolean.class) field.set(object, OptionalBoolean.empty());
                    else if (type == OptionalInt.class) field.set(object, OptionalInt.empty());
                    else if (type == Optional.class) field.set(object, Optional.empty());
                    else if (type == ByteBuf.class) field.set(object, ByteBufAllocator.DEFAULT.buffer(0));
                    else if (type == byte[].class) field.set(object, new byte[0]);
                    else if (type == org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition.class)
                        field.set(object, new SimpleBlockDefinition("unknown", 1, NbtMap.EMPTY));
                    else if (type == org.cloudburstmc.protocol.bedrock.data.command.CommandOriginData.class)
                        field.set(object, new org.cloudburstmc.protocol.bedrock.data.command.CommandOriginData(
                                org.cloudburstmc.protocol.bedrock.data.command.CommandOriginType.PLAYER,
                                new UUID(0, 0), "", 0));
                    else if (type == org.cloudburstmc.protocol.bedrock.data.skin.SerializedSkin.class)
                        field.set(object, org.cloudburstmc.protocol.bedrock.data.skin.SerializedSkin.of(
                                "test_skin", "", "{}", org.cloudburstmc.protocol.bedrock.data.skin.ImageData.EMPTY,
                                List.of(), org.cloudburstmc.protocol.bedrock.data.skin.ImageData.EMPTY,
                                "", "", "", false, false, false, false, "", "", "wide",
                                java.awt.Color.BLACK, List.of(), List.of(), false, false, ""));
                    else if (type == org.cloudburstmc.protocol.bedrock.data.entity.EntityLinkData.class)
                        field.set(object, new org.cloudburstmc.protocol.bedrock.data.entity.EntityLinkData(
                                1, 2, org.cloudburstmc.protocol.bedrock.data.entity.EntityLinkData.Type.RIDER,
                                false, false, 0f));
                    else if (type == org.cloudburstmc.protocol.bedrock.data.command.CommandEnumData.class)
                        field.set(object, new org.cloudburstmc.protocol.bedrock.data.command.CommandEnumData(
                                "test", Map.of(), false));
                    else if (type == org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitions.class)
                        field.set(object, new org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitions(Map.of()));
                    else if (type == org.cloudburstmc.protocol.bedrock.data.structure.StructureSettings.class)
                        field.set(object, sampleStructureSettings());
                    else if (type == org.cloudburstmc.protocol.bedrock.data.structure.StructureEditorData.class)
                        field.set(object, new org.cloudburstmc.protocol.bedrock.data.structure.StructureEditorData(
                                "test", "", "", false, false,
                                org.cloudburstmc.protocol.bedrock.data.structure.StructureBlockType.SAVE,
                                sampleStructureSettings(),
                                org.cloudburstmc.protocol.bedrock.data.structure.StructureRedstoneSaveMode.SAVES_TO_MEMORY));
                }
            }
            return object;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static org.cloudburstmc.protocol.bedrock.data.structure.StructureSettings sampleStructureSettings() {
        return new org.cloudburstmc.protocol.bedrock.data.structure.StructureSettings(
                "default", false, false, false, Vector3i.ZERO, Vector3i.ZERO, 0L,
                org.cloudburstmc.protocol.bedrock.data.structure.StructureRotation.NONE,
                org.cloudburstmc.protocol.bedrock.data.structure.StructureMirror.NONE,
                org.cloudburstmc.protocol.bedrock.data.structure.StructureAnimationMode.NONE,
                0f, 100f, 0, Vector3f.ZERO);
    }
}
