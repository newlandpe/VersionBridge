package io.github.chernegasergiy.versionbridge.waterdog;

import io.github.chernegasergiy.versionbridge.core.TranslationSession;
import io.github.chernegasergiy.versionbridge.core.Versions;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import java.util.List;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.EncodingSettings;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.ItemStackRequest;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.TextProcessingEventOrigin;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.CraftLoomAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.ItemStackRequestAction;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.InventoryContentPacket;
import org.cloudburstmc.protocol.bedrock.packet.InventorySlotPacket;
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket;
import org.cloudburstmc.protocol.bedrock.packet.ItemStackRequestPacket;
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
        }
        if (!warnings.isEmpty()) {
            throw new AssertionError("Unexpected bridge warnings: " + warnings);
        }
        System.out.println("PASS 1.19.0 inventory byte-level harness: " + checks + " checks");
    }

    private static BedrockPacketWrapper encode(BedrockCodec codec, BedrockPacket packet) {
        ByteBuf buffer = ByteBufAllocator.DEFAULT.buffer();
        int id = codec.getPacketDefinition(packet.getClass()).getId();
        VarInts.writeUnsignedInt(buffer, id);
        var helper = codec.createHelper();
        helper.setEncodingSettings(EncodingSettings.UNLIMITED);
        try {
            codec.tryEncode(helper, buffer, packet);
            return BedrockPacketWrapper.create(id, 0, 0, null, buffer);
        } catch (RuntimeException e) {
            buffer.release();
            throw e;
        }
    }

    private static BedrockPacket assertTranslated(List<BedrockPacketWrapper> packets, BedrockCodec target,
                                                  PacketRecipient recipient, Class<? extends BedrockPacket> expected,
                                                  String scenario) {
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
