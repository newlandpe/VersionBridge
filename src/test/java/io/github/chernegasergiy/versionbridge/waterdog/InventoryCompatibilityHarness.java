package io.github.chernegasergiy.versionbridge.waterdog;

import io.github.chernegasergiy.versionbridge.core.TranslationSession;
import io.github.chernegasergiy.versionbridge.core.Versions;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.List;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.EncodingSettings;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleBlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemVersion;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.CraftingDataType;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.RecipeUnlockingRequirement;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.ShapelessRecipeData;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.DefaultDescriptor;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ItemDescriptorWithCount;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.ItemStackRequest;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.TextProcessingEventOrigin;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.CraftLoomAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.ItemStackRequestAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryActionData;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventorySource;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.CraftingDataPacket;
import org.cloudburstmc.protocol.bedrock.packet.InventoryContentPacket;
import org.cloudburstmc.protocol.bedrock.packet.InventorySlotPacket;
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket;
import org.cloudburstmc.protocol.bedrock.packet.ItemComponentPacket;
import org.cloudburstmc.protocol.bedrock.packet.ItemStackRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;
import org.cloudburstmc.protocol.bedrock.codec.v527.Bedrock_v527;
import org.cloudburstmc.protocol.bedrock.codec.v2259.Bedrock_v2259;
import org.cloudburstmc.protocol.common.util.VarInts;

/** Byte-level inventory smoke checks for a 1.19.0 client connected to a 1.26.70 server. */
public final class InventoryCompatibilityHarness {
    private static final BedrockCodec CLIENT = Bedrock_v527.CODEC;
    private static final BedrockCodec SERVER = Bedrock_v2259.CODEC;
    private static int checks;

    public static void main(String[] args) {
        var warnings = new java.util.ArrayList<String>();
        try (var session = new TranslationSession(CLIENT, SERVER,
                Versions.steps(527, 2259).orElseThrow(), warnings::add)) {
            InventoryContentPacket content = new InventoryContentPacket();
            content.setContainerId(0);
            content.setContents(List.of(ItemData.AIR));
            BedrockPacketWrapper contentWire = encode(SERVER, content);
            List<BedrockPacketWrapper> contentOut;
            try {
                contentOut = session.clientbound(contentWire, ByteBufAllocator.DEFAULT);
            } finally {
                contentWire.release();
            }
            InventoryContentPacket decodedContent = (InventoryContentPacket) assertTranslated(
                    contentOut, CLIENT,
                    PacketRecipient.CLIENT, InventoryContentPacket.class, "server inventory content to 1.19.0");
            require(decodedContent.getContainerId() == 0 && decodedContent.getContents().size() == 1,
                    "inventory contents changed during translation");

            InventorySlotPacket slot = new InventorySlotPacket();
            slot.setContainerId(0);
            slot.setSlot(0);
            slot.setItem(ItemData.AIR);
            BedrockPacketWrapper slotWire = encode(SERVER, slot);
            List<BedrockPacketWrapper> slotOut;
            try {
                slotOut = session.clientbound(slotWire, ByteBufAllocator.DEFAULT);
            } finally {
                slotWire.release();
            }
            InventorySlotPacket decodedSlot = (InventorySlotPacket) assertTranslated(
                    slotOut, CLIENT,
                    PacketRecipient.CLIENT, InventorySlotPacket.class, "server inventory slot to 1.19.0");
            require(decodedSlot.getContainerId() == 0 && decodedSlot.getSlot() == 0,
                    "inventory slot changed during translation");

            InventoryTransactionPacket transaction = new InventoryTransactionPacket();
            transaction.setTransactionType(org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType.NORMAL);
            BedrockPacketWrapper txWire = encode(CLIENT, transaction);
            List<BedrockPacketWrapper> serverbound;
            try {
                serverbound = session.serverbound(txWire, ByteBufAllocator.DEFAULT);
            } finally {
                txWire.release();
            }
            InventoryTransactionPacket decodedTransaction = (InventoryTransactionPacket) assertTranslated(
                    serverbound, SERVER, PacketRecipient.SERVER,
                    InventoryTransactionPacket.class, "1.19.0 inventory transaction to server");
            require(decodedTransaction.getTransactionType() == transaction.getTransactionType(),
                    "inventory transaction type changed during translation");

            ItemStackRequestPacket request = new ItemStackRequestPacket();
            BedrockPacketWrapper requestWire = encode(CLIENT, request);
            List<BedrockPacketWrapper> requestOut;
            try {
                requestOut = session.serverbound(requestWire, ByteBufAllocator.DEFAULT);
            } finally {
                requestWire.release();
            }
            ItemStackRequestPacket decodedRequest = (ItemStackRequestPacket) assertTranslated(
                    requestOut, SERVER,
                    PacketRecipient.SERVER, ItemStackRequestPacket.class, "1.19.0 item stack request to server");
            require(decodedRequest.getRequests().isEmpty(), "empty item stack request changed during translation");

            ItemStackRequestPacket loomRequest = new ItemStackRequestPacket();
            loomRequest.getRequests().add(new ItemStackRequest(
                    1,
                    new ItemStackRequestAction[]{new CraftLoomAction("flo", 0)},
                    new String[0],
                    TextProcessingEventOrigin.BLOCK_ENTITY_DATA_TEXT));
            BedrockPacketWrapper loomWire = encode(CLIENT, loomRequest);
            List<BedrockPacketWrapper> loomOut;
            try {
                loomOut = session.serverbound(loomWire, ByteBufAllocator.DEFAULT);
            } finally {
                loomWire.release();
            }
            ItemStackRequestPacket decodedLoom = (ItemStackRequestPacket) assertTranslated(
                    loomOut, SERVER,
                    PacketRecipient.SERVER, ItemStackRequestPacket.class, "1.19.0 loom request to server");
            require(decodedLoom.getRequests().size() == 1
                    && decodedLoom.getRequests().get(0).getActions().length == 1
                    && decodedLoom.getRequests().get(0).getActions()[0] instanceof CraftLoomAction loom
                    && "flo".equals(loom.getPatternId()) && loom.getTimesCrafted() == 1,
                    "legacy CraftLoomAction timesCrafted was not normalized to 1");

            // Verify TranslatingCodecHelper uses direct forwarding (not Proxy) and remaps items via writeArray/writeInventoryActions
            verifyDirectForwardingAndRemapping(session);
        }
        verifyRenamedRecipeIngredient();
        if (!warnings.isEmpty()) {
            throw new AssertionError("Unexpected bridge warnings: " + warnings);
        }
        System.out.println("PASS 1.19.0 inventory byte-level harness: " + checks + " checks");
    }

    private static void verifyDirectForwardingAndRemapping(TranslationSession session) {
        try {
            Field clientHelperField = TranslationSession.class.getDeclaredField("clientWriteHelper");
            Field serverHelperField = TranslationSession.class.getDeclaredField("serverWriteHelper");
            clientHelperField.setAccessible(true);
            serverHelperField.setAccessible(true);
            require(!Proxy.isProxyClass(clientHelperField.get(session).getClass()),
                    "clientWriteHelper must not use java.lang.reflect.Proxy");
            require(!Proxy.isProxyClass(serverHelperField.get(session).getClass()),
                    "serverWriteHelper must not use java.lang.reflect.Proxy");
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Failed to inspect write helpers", e);
        }

        // Prime StartGame + ItemComponent with a distinct server runtime ID for minecraft:stone
        final int serverStoneId = 900;
        StartGamePacket start = fillDefaults(new StartGamePacket());
        start.setBlockNetworkIdsHashed(true);
        BedrockPacketWrapper startWire = encode(SERVER, start);
        try {
            session.clientbound(startWire, ByteBufAllocator.DEFAULT).forEach(BedrockPacketWrapper::release);
        } finally {
            startWire.release();
        }
        ItemComponentPacket components = new ItemComponentPacket();
        components.getItems().add(new SimpleItemDefinition("minecraft:stone", serverStoneId, ItemVersion.LEGACY, false, NbtMap.EMPTY));
        BedrockPacketWrapper compWire = encode(SERVER, components);
        List<BedrockPacketWrapper> startupOut;
        try {
            startupOut = session.clientbound(compWire, ByteBufAllocator.DEFAULT);
        } finally {
            compWire.release();
        }
        int clientStoneId = -1;
        try {
            require(startupOut.size() == 2, "expected StartGame + ItemComponent release");
            BedrockPacketWrapper startOut = startupOut.get(0);
            var buf = startOut.getPacketBuffer().retainedSlice();
            try {
                VarInts.readUnsignedInt(buf);
                var helper = CLIENT.createHelper();
                helper.setEncodingSettings(EncodingSettings.UNLIMITED);
                StartGamePacket decodedStart = (StartGamePacket) CLIENT.tryDecode(
                        helper, buf, startOut.getPacketId(), PacketRecipient.CLIENT);
                for (ItemDefinition def : decodedStart.getItemDefinitions()) {
                    if ("minecraft:stone".equals(def.getIdentifier())) {
                        clientStoneId = def.getRuntimeId();
                        break;
                    }
                }
            } finally {
                buf.release();
            }
        } finally {
            startupOut.forEach(BedrockPacketWrapper::release);
        }
        require(clientStoneId > 0 && clientStoneId != serverStoneId,
                "expected distinct client runtime ID for minecraft:stone, got " + clientStoneId);

        // S->C InventoryContentPacket exercises writeArray(..., BedrockCodecHelper::writeItem)
        ItemData serverStone = ItemData.builder()
                .definition(new SimpleItemDefinition("minecraft:stone", serverStoneId, ItemVersion.LEGACY, false, NbtMap.EMPTY))
                .count(3)
                .build();
        InventoryContentPacket stoneContent = new InventoryContentPacket();
        stoneContent.setContainerId(0);
        stoneContent.setContents(List.of(serverStone));
        BedrockPacketWrapper stoneWire = encode(SERVER, stoneContent, serverStoneId, "minecraft:stone");
        List<BedrockPacketWrapper> stoneOut;
        try {
            stoneOut = session.clientbound(stoneWire, ByteBufAllocator.DEFAULT);
        } finally {
            stoneWire.release();
        }
        InventoryContentPacket decodedStoneContent = (InventoryContentPacket) assertTranslated(
                stoneOut, CLIENT, PacketRecipient.CLIENT, InventoryContentPacket.class,
                "InventoryContent writeArray item remap S->C", clientStoneId, "minecraft:stone");
        require(decodedStoneContent.getContents().size() == 1
                && decodedStoneContent.getContents().get(0).getDefinition().getRuntimeId() == clientStoneId,
                "server stone runtime ID was not remapped to client runtime ID");

        // C->S InventoryTransactionPacket exercises writeInventoryActions
        ItemData clientStone = ItemData.builder()
                .definition(new SimpleItemDefinition("minecraft:stone", clientStoneId, ItemVersion.LEGACY, false, NbtMap.EMPTY))
                .count(3)
                .build();
        InventoryTransactionPacket tx = new InventoryTransactionPacket();
        tx.setTransactionType(InventoryTransactionType.NORMAL);
        tx.getActions().add(new InventoryActionData(
                InventorySource.fromContainerWindowId(0), 0, clientStone, ItemData.AIR, 0));
        BedrockPacketWrapper txWire = encode(CLIENT, tx, clientStoneId, "minecraft:stone");
        List<BedrockPacketWrapper> txOut;
        try {
            txOut = session.serverbound(txWire, ByteBufAllocator.DEFAULT);
        } finally {
            txWire.release();
        }
        InventoryTransactionPacket decodedTx = (InventoryTransactionPacket) assertTranslated(
                txOut, SERVER, PacketRecipient.SERVER, InventoryTransactionPacket.class,
                "InventoryTransaction writeInventoryActions item remap C->S", serverStoneId, "minecraft:stone");
        require(decodedTx.getActions().size() == 1
                && decodedTx.getActions().get(0).getFromItem().getDefinition().getRuntimeId() == serverStoneId,
                "client stone runtime ID in InventoryActionData was not remapped to server runtime ID");
    }

    /** Recipes pass through the remapper twice; renamed ingredients and block results must survive both. */
    private static void verifyRenamedRecipeIngredient() {
        final int[] blockPair = remappedBlockPair();
        var warnings = new java.util.ArrayList<String>();
        try (var session = new TranslationSession(CLIENT, SERVER,
                Versions.steps(527, 2259).orElseThrow(), warnings::add)) {
            StartGamePacket start = fillDefaults(new StartGamePacket());
            start.setBlockNetworkIdsHashed(true);
            BedrockPacketWrapper startWire = encode(SERVER, start);
            try {
                session.clientbound(startWire, ByteBufAllocator.DEFAULT).forEach(BedrockPacketWrapper::release);
            } finally {
                startWire.release();
            }
            ItemDefinition scute = new SimpleItemDefinition(
                    "minecraft:turtle_scute", 900, ItemVersion.LEGACY, false, NbtMap.EMPTY);
            ItemDefinition stone = new SimpleItemDefinition(
                    "minecraft:stone", 901, ItemVersion.LEGACY, false, NbtMap.EMPTY);
            ItemComponentPacket components = new ItemComponentPacket();
            components.getItems().add(scute);
            components.getItems().add(stone);
            BedrockPacketWrapper componentWire = encode(SERVER, components);
            try {
                session.clientbound(componentWire, ByteBufAllocator.DEFAULT).forEach(BedrockPacketWrapper::release);
            } finally {
                componentWire.release();
            }

            CraftingDataPacket crafting = new CraftingDataPacket();
            crafting.getShapelessData().add(ShapelessRecipeData.of(CraftingDataType.SHAPELESS, "test:scute",
                    List.of(new ItemDescriptorWithCount(
                            new DefaultDescriptor(scute, 32767, "minecraft:turtle_scute"), 1)),
                    List.of(ItemData.builder().definition(stone).count(1)
                            .blockDefinition(new SimpleBlockDefinition("unknown", blockPair[0], NbtMap.EMPTY))
                            .build()),
                    new java.util.UUID(0, 1), "crafting_table", 0, 1,
                    RecipeUnlockingRequirement.INVALID));
            var serverHelper = SERVER.createHelper();
            serverHelper.setEncodingSettings(EncodingSettings.UNLIMITED);
            ByteBuf buffer = ByteBufAllocator.DEFAULT.buffer();
            int id = SERVER.getPacketDefinition(CraftingDataPacket.class).getId();
            VarInts.writeUnsignedInt(buffer, id);
            SERVER.tryEncode(serverHelper, buffer, crafting);
            BedrockPacketWrapper wire = BedrockPacketWrapper.create(id, 0, 0, null, buffer);
            List<BedrockPacketWrapper> out;
            try {
                out = session.clientbound(wire, ByteBufAllocator.DEFAULT);
            } finally {
                wire.release();
            }
            require(out.size() == 1, "crafting data was dropped: " + warnings);
            BedrockPacketWrapper wrapper = out.get(0);
            ByteBuf slice = wrapper.getPacketBuffer().retainedSlice();
            try {
                VarInts.readUnsignedInt(slice);
                var helper = CLIENT.createHelper();
                helper.setEncodingSettings(EncodingSettings.UNLIMITED);
                helper.setItemDefinitions(singleItemRegistry(0, "minecraft:air"));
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
                CraftingDataPacket decoded = (CraftingDataPacket) CLIENT.tryDecode(
                        helper, slice, wrapper.getPacketId(), PacketRecipient.CLIENT);
                require(decoded.getCraftingData().size() == 1, "recipe was dropped");
                ShapelessRecipeData recipe = (ShapelessRecipeData) decoded.getCraftingData().get(0);
                require(recipe.getIngredients().get(0).getDescriptor() instanceof DefaultDescriptor d
                        && d.getItemId() != null && d.getItemId().getRuntimeId() != 0
                        && d.getItemId().getRuntimeId() != 900,
                        "renamed recipe ingredient was emptied or not remapped");
                require(recipe.getResults().get(0).getBlockDefinition().getRuntimeId() == blockPair[1],
                        "recipe result block was remapped twice");
                System.out.println("OK   1.19.0 recipe with renamed ingredient");
            } finally {
                slice.release();
                out.forEach(BedrockPacketWrapper::release);
            }
        }
    }

    /** @return {server hash, client ID} of a block that would break if it were remapped a second time. */
    private static int[] remappedBlockPair() {
        var mapping = io.github.chernegasergiy.versionbridge.block.BlockMapping.forProtocol(527);
        try (var in = new java.io.DataInputStream(new java.util.zip.GZIPInputStream(
                InventoryCompatibilityHarness.class.getResourceAsStream("/blocks/527.bin.gz")))) {
            int fallback = in.readInt();
            for (int i = in.readInt(); i > 0; i--) {
                int server = in.readInt();
                int client = in.readInt();
                if (client != 0 && client != fallback && !mapping.knows(client)) return new int[] {server, client};
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        throw new AssertionError("no suitable block mapping");
    }

    private static <T> T fillDefaults(T object) {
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
                else if (type == NbtMap.class) field.set(object, NbtMap.EMPTY);
                else if (type == org.cloudburstmc.protocol.common.util.OptionalBoolean.class)
                    field.set(object, org.cloudburstmc.protocol.common.util.OptionalBoolean.empty());
                else if (type == java.util.OptionalInt.class) field.set(object, java.util.OptionalInt.empty());
                else if (type == java.util.Optional.class) field.set(object, java.util.Optional.empty());
            }
            return object;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static BedrockPacketWrapper encode(BedrockCodec codec, BedrockPacket packet) {
        return encode(codec, packet, 0, null);
    }

    private static BedrockPacketWrapper encode(BedrockCodec codec, BedrockPacket packet,
                                               int stoneId, String stoneName) {
        ByteBuf buffer = ByteBufAllocator.DEFAULT.buffer();
        int id = codec.getPacketDefinition(packet.getClass()).getId();
        VarInts.writeUnsignedInt(buffer, id);
        var helper = codec.createHelper();
        helper.setEncodingSettings(EncodingSettings.UNLIMITED);
        if (stoneName != null) {
            helper.setItemDefinitions(singleItemRegistry(stoneId, stoneName));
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
        }
        try {
            codec.tryEncode(helper, buffer, packet);
            return BedrockPacketWrapper.create(id, 0, 0, null, buffer);
        } catch (RuntimeException e) {
            buffer.release();
            throw e;
        }
    }

    private static org.cloudburstmc.protocol.common.DefinitionRegistry<ItemDefinition> singleItemRegistry(
            int runtimeId, String identifier) {
        ItemDefinition def = new SimpleItemDefinition(identifier, runtimeId, false);
        return new org.cloudburstmc.protocol.common.DefinitionRegistry<>() {
            @Override
            public ItemDefinition getDefinition(int id) {
                return id == runtimeId ? def : new SimpleItemDefinition("unknown", id, false);
            }

            @Override
            public ItemDefinition getDefinition(String name) {
                return identifier.equals(name) ? def : null;
            }

            @Override
            public boolean isRegistered(ItemDefinition definition) {
                return true;
            }
        };
    }

    private static BedrockPacket assertTranslated(List<BedrockPacketWrapper> packets, BedrockCodec target,
                                                  PacketRecipient recipient, Class<? extends BedrockPacket> expected,
                                                  String scenario) {
        return assertTranslated(packets, target, recipient, expected, scenario, 0, null);
    }

    private static BedrockPacket assertTranslated(List<BedrockPacketWrapper> packets, BedrockCodec target,
                                                  PacketRecipient recipient, Class<? extends BedrockPacket> expected,
                                                  String scenario, int stoneId, String stoneName) {
        try {
            if (packets.size() != 1) {
                throw new AssertionError(scenario + ": expected one packet, got " + packets.size());
            }
            BedrockPacketWrapper wrapper = packets.get(0);
            ByteBuf buffer = wrapper.getPacketBuffer().retainedSlice();
            try {
                VarInts.readUnsignedInt(buffer);
                var helper = target.createHelper();
                helper.setEncodingSettings(EncodingSettings.UNLIMITED);
                if (stoneName != null) {
                    helper.setItemDefinitions(singleItemRegistry(stoneId, stoneName));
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
                }
                BedrockPacket decoded = target.tryDecode(helper, buffer, wrapper.getPacketId(), recipient);
                if (!expected.isInstance(decoded)) {
                    throw new AssertionError(scenario + ": decoded " + decoded.getClass().getSimpleName());
                }
                checks++;
                System.out.println("OK   " + scenario);
                return decoded;
            } finally {
                buffer.release();
            }
        } finally {
            packets.forEach(BedrockPacketWrapper::release);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private InventoryCompatibilityHarness() {
    }
}
