package io.github.chernegasergiy.versionbridge.core;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.ReferenceCounted;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.PacketDirection;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.data.EncodingSettings;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.data.definitions.*;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ItemDescriptorWithCount;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.cloudburstmc.protocol.common.DefinitionRegistry;
import org.cloudburstmc.protocol.common.NamedDefinition;
import org.cloudburstmc.protocol.common.SimpleDefinitionRegistry;
import org.cloudburstmc.protocol.common.util.VarInts;

/** Translation state for one proxy → server connection. Independent of WaterdogPE. */
public final class TranslationSession implements TranslationContext, AutoCloseable {
    /**
     * Pure packets verified to have no TypeMap lookups, block/item IDs, or entity-filter hooks.
     * Raw passthrough activates only after StartGame is written and only when packet ID, recipient,
     * and exact serializer class match between client and server codecs.
     */
    private static final List<Class<? extends BedrockPacket>> RAW_PASSTHROUGH_PACKETS = List.of(
            NetworkStackLatencyPacket.class,
            SetTimePacket.class,
            ChunkRadiusUpdatedPacket.class,
            SetLocalPlayerAsInitializedPacket.class,
            NetworkChunkPublisherUpdatePacket.class,
            MovePlayerPacket.class
    );

    private final BedrockCodec clientCodec;
    private final BedrockCodec serverCodec;
    private final BedrockCodecHelper rawClientHelper;
    private final BedrockCodecHelper rawServerHelper;
    private final BedrockCodecHelper clientReadHelper;
    private final BedrockCodecHelper serverReadHelper;
    private final BedrockCodecHelper clientWriteHelper;
    private final BedrockCodecHelper serverWriteHelper;
    private final EntityDataSanitizer entityDataSanitizer;
    private final CommandParamSanitizer commandParamSanitizer;
    private final CodecEventSanitizer codecEventSanitizer;
    private final BitSet passthroughClientbound = new BitSet();
    private final BitSet passthroughServerbound = new BitSet();
    private boolean passthroughReady;
    private UnaryOperator<ItemData> itemToClient = UnaryOperator.identity();
    private UnaryOperator<ItemData> itemToServer = UnaryOperator.identity();
    private UnaryOperator<ItemDescriptorWithCount> ingredientToClient = UnaryOperator.identity();
    private UnaryOperator<ItemDescriptorWithCount> ingredientToServer = UnaryOperator.identity();
    private final List<ProtocolStep> steps;
    private final Consumer<String> logger;
    private final Consumer<String> rejecter;
    private Consumer<LoginPacket> loginUpgrader = login -> {};
    /** -Dversionbridge.trace=true: log every packet (for the test environment). */
    private final boolean trace = Boolean.getBoolean("versionbridge.trace");
    private final Set<String> warnings = new HashSet<>();

    public TranslationSession(BedrockCodec clientCodec, BedrockCodec serverCodec,
                              List<ProtocolStep> steps, Consumer<String> logger) {
        this(clientCodec, serverCodec, steps, logger, logger);
    }

    public TranslationSession(BedrockCodec clientCodec, BedrockCodec serverCodec, List<ProtocolStep> steps,
                              Consumer<String> logger, Consumer<String> rejecter) {
        this.rejecter = rejecter;
        this.clientCodec = clientCodec;
        this.serverCodec = serverCodec;
        this.rawClientHelper = newHelper(clientCodec);
        this.rawServerHelper = newHelper(serverCodec);
        this.clientReadHelper = newHelper(clientCodec);
        this.serverReadHelper = newHelper(serverCodec);
        this.entityDataSanitizer = EntityDataSanitizer.forHelper(rawClientHelper);
        this.commandParamSanitizer = CommandParamSanitizer.forCodec(clientCodec);
        this.codecEventSanitizer = CodecEventSanitizer.forCodec(clientCodec);
        this.clientWriteHelper = TranslatingCodecHelper.wrap(
                rawClientHelper,
                item -> itemToClient.apply(item),
                ingredient -> ingredientToClient.apply(ingredient),
                this::sanitizeEntityData
        );
        this.serverWriteHelper = TranslatingCodecHelper.wrap(
                rawServerHelper,
                item -> itemToServer.apply(item),
                ingredient -> ingredientToServer.apply(ingredient),
                ignored -> {}
        );
        this.steps = steps;
        this.logger = logger;
        for (Class<? extends BedrockPacket> cls : RAW_PASSTHROUGH_PACKETS) {
            var clientDef = clientCodec.getPacketDefinition(cls);
            var serverDef = serverCodec.getPacketDefinition(cls);
            if (clientDef == null || serverDef == null
                    || clientDef.getId() != serverDef.getId()
                    || clientDef.getSerializer().getClass() != serverDef.getSerializer().getClass()) {
                continue;
            }
            if (serverDef.getRecipient() != PacketRecipient.SERVER
                    && clientDef.getRecipient() != PacketRecipient.SERVER) {
                passthroughClientbound.set(clientDef.getId());
            }
            if (serverDef.getRecipient() != PacketRecipient.CLIENT
                    && clientDef.getRecipient() != PacketRecipient.CLIENT) {
                passthroughServerbound.set(clientDef.getId());
            }
        }
    }

    boolean canPassthrough(int packetId, boolean toClient) {
        return passthroughReady && !trace && packetId >= 0
                && (toClient ? passthroughClientbound.get(packetId) : passthroughServerbound.get(packetId));
    }

    /** Replaces a server packet with zero, one, or more packets for the client. */
    public List<BedrockPacketWrapper> clientbound(BedrockPacketWrapper wrapper, ByteBufAllocator alloc) {
        return translate(wrapper, alloc, true);
    }

    public List<BedrockPacketWrapper> serverbound(BedrockPacketWrapper wrapper, ByteBufAllocator alloc) {
        return translate(wrapper, alloc, false);
    }

    /** For clients before 1.19.30: their codec lacks this packet, so write it directly for the server. */
    public BedrockPacketWrapper requestNetworkSettings(ByteBufAllocator alloc) {
        RequestNetworkSettingsPacket request = new RequestNetworkSettingsPacket();
        request.setProtocolVersion(serverProtocol());
        return write(request, false, 0, 0, alloc);
    }

    private List<BedrockPacketWrapper> translate(BedrockPacketWrapper wrapper, ByteBufAllocator alloc, boolean toClient) {
        if (wrapper.getPacketBuffer() != null && canPassthrough(wrapper.getPacketId(), toClient)) {
            ByteBuf slice = wrapper.getPacketBuffer().retainedSlice();
            BedrockPacketWrapper out = BedrockPacketWrapper.create(
                    wrapper.getPacketId(), wrapper.getSenderSubClientId(), wrapper.getTargetSubClientId(), null, slice);
            out.setHeaderLength(wrapper.getHeaderLength());
            return List.of(out);
        }
        BedrockCodec from = toClient ? serverCodec : clientCodec;
        BedrockCodecHelper rawFromHelper = toClient ? rawServerHelper : rawClientHelper;
        BedrockCodecHelper fromHelper = toClient ? serverReadHelper : clientReadHelper;
        BedrockCodec fallback = toClient ? clientCodec : serverCodec;
        BedrockCodecHelper fallbackHelper = toClient ? clientReadHelper : serverReadHelper;
        PacketRecipient recipient = toClient ? PacketRecipient.CLIENT : PacketRecipient.SERVER;
        int sender = wrapper.getSenderSubClientId();
        int target = wrapper.getTargetSubClientId();
        List<BedrockPacketWrapper> result = new ArrayList<>(1);
        List<BedrockPacket> packets = null;
        List<BedrockPacket> next = null;
        int writeIndex = 0;
        boolean writing = false;
        try {
            BedrockPacket packet = read(wrapper, from, rawFromHelper, fromHelper, fallback, fallbackHelper, recipient, alloc);
            packets = List.of(packet);
            observe(packet);
            // Toward the client, start with the newest step; toward the server, start with the oldest.
            for (int i = 0; i < steps.size(); i++) {
                ProtocolStep step = steps.get(toClient ? steps.size() - 1 - i : i);
                next = new ArrayList<>(1);
                for (BedrockPacket p : packets) {
                    if (toClient) {
                        step.clientbound(p, this, next::add);
                    } else {
                        step.serverbound(p, this, next::add);
                    }
                }
                packets = next;
                next = null;
            }
            if (trace) {
                // Log names only: Login content contains player tokens.
                logger.accept((toClient ? "S->C " : "C->S ") + packet.getClass().getSimpleName()
                        + " => " + packets.stream().map(p -> p.getClass().getSimpleName()).toList());
                for (BedrockPacket translated : packets) {
                    if (translated instanceof StartGamePacket start) {
                        logger.accept("[VersionBridge] StartGame target details: hashed="
                                + start.isBlockNetworkIdsHashed() + ", blocks="
                                + (start.getBlockPalette() == null ? -1 : start.getBlockPalette().size())
                                + ", blockProperties=" + (start.getBlockProperties() == null ? -1 : start.getBlockProperties().size())
                                + ", items=" + (start.getItemDefinitions() == null ? -1 : start.getItemDefinitions().size())
                                + ", gamerules=" + (start.getGamerules() == null ? -1 : start.getGamerules().size())
                                + ", experiments=" + (start.getExperiments() == null ? -1 : start.getExperiments().size())
                                + ", dimension=" + start.getDimensionId() + ", generator=" + start.getGeneratorId()
                                + ", movement=" + start.getAuthoritativeMovementMode()
                                + ", clientSideGeneration=" + start.isClientSideGenerationEnabled()
                                + ", checksum=" + start.getBlockRegistryChecksum()
                                + ", blockPropertyNames=" + (start.getBlockProperties() == null ? "null"
                                : start.getBlockProperties().stream().map(p -> p.getName()).toList()));
                    }
                }
            }
            writing = true;
            for (; writeIndex < packets.size(); writeIndex++) {
                BedrockPacketWrapper written = write(packets.get(writeIndex), toClient, sender, target, alloc);
                if (written != null) {
                    result.add(written);
                }
            }
        } catch (Throwable t) {
            releasePackets(packets, next, writing ? writeIndex + 1 : 0);
            for (BedrockPacketWrapper out : result) {
                ReferenceCountUtil.safeRelease(out);
            }
            result.clear();
            if (t instanceof Exception e) {
                warnOnce("Packet " + wrapper.getPacketId() + (toClient ? " from server" : " from client")
                        + " failed to translate and was dropped: " + e);
            } else {
                throw t;
            }
        }
        return result;
    }

    private static void releasePackets(List<BedrockPacket> packets, List<BedrockPacket> next, int startIndex) {
        if ((packets == null || startIndex >= packets.size()) && (next == null || next.isEmpty())) {
            return;
        }
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (packets != null) {
            for (int i = startIndex; i < packets.size(); i++) {
                Object p = packets.get(i);
                if (p != null && seen.add(p)) {
                    releaseIfLive(p);
                }
            }
        }
        if (next != null) {
            for (BedrockPacket p : next) {
                if (p != null && seen.add(p)) {
                    releaseIfLive(p);
                }
            }
        }
    }

    private static void releaseIfLive(Object obj) {
        if (obj instanceof ReferenceCounted rc && rc.refCnt() > 0) {
            ReferenceCountUtil.safeRelease(rc);
        }
    }

    private BedrockPacket read(BedrockPacketWrapper wrapper, BedrockCodec codec, BedrockCodecHelper encodeHelper,
                               BedrockCodecHelper decodeHelper, BedrockCodec fallback, BedrockCodecHelper fallbackHelper,
                               PacketRecipient recipient, ByteBufAllocator alloc) {
        ByteBuf buf;
        int id = wrapper.getPacketId();
        if (wrapper.getPacketBuffer() != null) {
            buf = wrapper.getPacketBuffer().retainedSlice();
            try {
                VarInts.readUnsignedInt(buf); // header
                return decodeWithFallback(id, buf, codec, decodeHelper, fallback, fallbackHelper, recipient);
            } finally {
                ReferenceCountUtil.safeRelease(buf);
            }
        }
        // The proxy created an object without a buffer: serialize it to get an independent copy.
        BedrockPacket source = wrapper.getPacket();
        if (source instanceof UnknownPacket unknown) {
            id = unknown.getPacketId();
            buf = unknown.getPayload().retainedDuplicate();
            try {
                return decodeWithFallback(id, buf, codec, decodeHelper, fallback, fallbackHelper, recipient);
            } finally {
                ReferenceCountUtil.safeRelease(buf);
            }
        }
        id = codec.getPacketDefinition(source.getClass()).getId();
        buf = alloc.buffer();
        try {
            codec.tryEncode(encodeHelper, buf, source);
            return decodeWithFallback(id, buf, codec, decodeHelper, fallback, fallbackHelper, recipient);
        } finally {
            ReferenceCountUtil.safeRelease(buf);
        }
    }

    private BedrockPacket decodeWithFallback(int id, ByteBuf buf, BedrockCodec codec, BedrockCodecHelper helper,
                                             BedrockCodec fallback, BedrockCodecHelper fallbackHelper,
                                             PacketRecipient recipient) {
        BedrockPacket packet = codec.tryDecode(helper, buf, id, recipient);
        if (!(packet instanceof UnknownPacket unknown)) {
            return packet;
        }
        if (fallback.getPacketDefinition(id) == null) {
            warnOnce("Cannot recover unknown packet id=0x" + Integer.toHexString(id)
                    + " sourceProtocol=" + codec.getProtocolVersion()
                    + " sourceDefinition=" + packetDefinition(codec, id)
                    + " fallbackProtocol=" + fallback.getProtocolVersion()
                    + " fallbackDefinition=" + packetDefinition(fallback, id)
                    + " recipient=" + recipient);
            return packet;
        }

        ByteBuf fallbackBuffer = unknown.getPayload().retainedDuplicate();
        unknown.release();
        try {
            BedrockPacket recovered = fallback.tryDecode(fallbackHelper, fallbackBuffer, id, recipient);
            warnOnce("Packet 0x" + Integer.toHexString(id) + " decoded with fallback codec "
                    + fallback.getProtocolVersion() + " after protocol " + codec.getProtocolVersion()
                    + " returned UnknownPacket");
            return recovered;
        } finally {
            ReferenceCountUtil.safeRelease(fallbackBuffer);
        }
    }

    private static String packetDefinition(BedrockCodec codec, int id) {
        var definition = codec.getPacketDefinition(id);
        return definition == null ? "missing" : definition.getFactory().get().getClass().getSimpleName()
                + "/" + definition.getRecipient();
    }

    private BedrockPacketWrapper write(BedrockPacket packet, boolean toClient, int sender, int target,
                                       ByteBufAllocator alloc) {
        BedrockCodec codec = toClient ? clientCodec : serverCodec;
        ByteBuf buf = null;
        try {
            if (packet instanceof UnknownPacket unknown) {
                String direction = toClient ? "server -> client" : "client -> server";
                BedrockCodec source = toClient ? serverCodec : clientCodec;
                warnOnce("Dropped unknown packet " + direction + " id=0x"
                        + Integer.toHexString(unknown.getPacketId()) + " targetProtocol=" + codec.getProtocolVersion()
                        + " sourceDefinition=" + packetDefinition(source, unknown.getPacketId())
                        + " targetDefinition=" + packetDefinition(codec, unknown.getPacketId())
                        + " payloadBytes=" + unknown.getPayload().readableBytes());
                return null;
            }
            if (codec.getPacketDefinition(packet.getClass()) == null) {
                warnOnce(packet.getClass().getSimpleName() + " does not exist in protocol " + codec.getProtocolVersion());
                return null;
            }
            if (toClient && packet instanceof AvailableCommandsPacket commands && commandParamSanitizer != null) {
                commandParamSanitizer.sanitize(commands);
            }
            if (toClient && codecEventSanitizer != null && !codecEventSanitizer.sanitizeClientbound(packet)) {
                return null;
            }
            int id = codec.getPacketDefinition(packet.getClass()).getId();
            BedrockCodecHelper helper = toClient ? clientWriteHelper : serverWriteHelper;
            buf = alloc.buffer();
            VarInts.writeUnsignedInt(buf, id & 0x3ff | (sender & 3) << 10 | (target & 3) << 12);
            int headerLength = buf.readableBytes();
            try {
                codec.tryEncode(helper, buf, packet);
            } catch (Exception first) {
                if (!hasCause(first, NullPointerException.class) || !MethodHandleNormalizer.fillNulls(packet)) {
                    throw first;
                }
                buf.clear();
                VarInts.writeUnsignedInt(buf, id & 0x3ff | (sender & 3) << 10 | (target & 3) << 12);
                headerLength = buf.readableBytes();
                codec.tryEncode(helper, buf, packet);
                warnOnce("Auto-filled null field(s) in " + packet.getClass().getSimpleName()
                        + " for protocol " + codec.getProtocolVersion());
            }
            BedrockPacketWrapper wrapper = BedrockPacketWrapper.create(id, sender, target, null, buf);
            wrapper.setHeaderLength((byte) headerLength);
            buf = null;
            if (toClient && packet instanceof StartGamePacket) {
                passthroughReady = true;
            }
            return wrapper;
        } catch (Exception e) {
            warnOnce("Failed to encode " + packet.getClass().getSimpleName() + " for protocol "
                    + codec.getProtocolVersion() + ": " + e);
            return null;
        } finally {
            ReferenceCountUtil.safeRelease(buf);
            releaseIfLive(packet);
        }
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> target) {
        for (Throwable cur = error; cur != null; cur = cur.getCause()) {
            if (target.isInstance(cur)) {
                return true;
            }
        }
        return false;
    }

    private void observe(BedrockPacket packet) {
        if (packet instanceof CameraPresetsPacket presets) {
            SimpleDefinitionRegistry.Builder<NamedDefinition> builder = SimpleDefinitionRegistry.builder();
            int id = 0;
            for (var preset : presets.getPresets()) {
                builder.add(new SimpleNamedDefinition(preset.getIdentifier(), id++));
            }
            var registry = builder.build();
            rawClientHelper.setCameraPresetDefinitions(registry);
            rawServerHelper.setCameraPresetDefinitions(registry);
            clientReadHelper.setCameraPresetDefinitions(registry);
            serverReadHelper.setCameraPresetDefinitions(registry);
        }
    }

    @Override
    public void serverItemDefinitions(Collection<ItemDefinition> definitions) {
        DefinitionRegistry<ItemDefinition> registry = itemRegistry(definitions);
        rawServerHelper.setItemDefinitions(registry);
        serverReadHelper.setItemDefinitions(registry);
    }

    @Override
    public void clientItemDefinitions(Collection<ItemDefinition> definitions) {
        DefinitionRegistry<ItemDefinition> registry = itemRegistry(definitions);
        rawClientHelper.setItemDefinitions(registry);
        clientReadHelper.setItemDefinitions(registry);
    }

    @Override
    public void blockMapping(BlockMapping mapping) {
        if (mapping == null) {
            return;
        }
        serverReadHelper.setBlockDefinitions(registry(new HashMap<>(),
                serverHash -> serverHash == 0
                        ? new TranslatedBlockDefinition(0, true)
                        : new TranslatedBlockDefinition(mapping.toClient(serverHash), mapping.knows(serverHash))));
        clientReadHelper.setBlockDefinitions(registry(new HashMap<>(),
                clientId -> new TranslatedBlockDefinition(mapping.toServer(clientId), true)));
    }

    @Override
    public void itemRemappers(
            UnaryOperator<ItemData> toClient,
            UnaryOperator<ItemData> toServer,
            UnaryOperator<ItemDescriptorWithCount> ingredientToClient,
            UnaryOperator<ItemDescriptorWithCount> ingredientToServer
    ) {
        this.itemToClient = toClient;
        this.itemToServer = toServer;
        this.ingredientToClient = ingredientToClient;
        this.ingredientToServer = ingredientToServer;
    }

    @Override
    public void sanitizeEntityData(EntityDataMap metadata) {
        if (entityDataSanitizer != null) {
            entityDataSanitizer.sanitize(metadata);
        }
    }

    private static DefinitionRegistry<ItemDefinition> itemRegistry(Collection<ItemDefinition> definitions) {
        Map<Integer, ItemDefinition> byId = new HashMap<>();
        Map<String, ItemDefinition> byName = new HashMap<>();
        definitions.forEach(d -> {
            byId.put(d.getRuntimeId(), d);
            if (d.getIdentifier() != null) {
                byName.put(d.getIdentifier(), d);
            }
        });
        return itemRegistry(byId, byName);
    }

    private static BedrockCodecHelper newHelper(BedrockCodec codec) {
        BedrockCodecHelper helper = codec.createHelper();
        helper.setEncodingSettings(EncodingSettings.UNLIMITED);
        helper.setItemDefinitions(itemRegistry(new HashMap<>(), new HashMap<>()));
        helper.setBlockDefinitions(TranslationSession.<BlockDefinition>registry(new HashMap<>(),
                id -> new SimpleBlockDefinition("unknown", id, NbtMap.EMPTY)));
        return helper;
    }

    private static DefinitionRegistry<ItemDefinition> itemRegistry(
            Map<Integer, ItemDefinition> byId, Map<String, ItemDefinition> byName) {
        return new DefinitionRegistry<ItemDefinition>() {
            @Override
            public ItemDefinition getDefinition(int runtimeId) {
                return byId.computeIfAbsent(runtimeId, id -> new SimpleItemDefinition("unknown", id, false));
            }

            @Override
            public ItemDefinition getDefinition(String identifier) {
                return byName.get(identifier);
            }

            @Override
            public boolean isRegistered(ItemDefinition definition) {
                return true;
            }
        };
    }

    private static <D extends org.cloudburstmc.protocol.common.Definition> DefinitionRegistry<D> registry(
            Map<Integer, D> known, java.util.function.IntFunction<D> fallback) {
        return new DefinitionRegistry<D>() {
            @Override
            public D getDefinition(int runtimeId) {
                return known.computeIfAbsent(runtimeId, fallback::apply);
            }

            @Override
            public boolean isRegistered(D definition) {
                return true;
            }
        };
    }

    @Override
    public int clientProtocol() {
        return clientCodec.getProtocolVersion();
    }

    @Override
    public int serverProtocol() {
        return serverCodec.getProtocolVersion();
    }

    @Override
    public void warnOnce(String message) {
        if (warnings.add(message)) {
            logger.accept(message);
        }
    }

    public void loginUpgrader(Consumer<LoginPacket> upgrader) {
        this.loginUpgrader = upgrader;
    }

    @Override
    public void upgradeLogin(LoginPacket login) {
        loginUpgrader.accept(login);
    }

    @Override
    public void reject(String reason) {
        passthroughReady = false;
        rejecter.accept(reason);
    }

    @Override
    public void close() {
        steps.forEach(ProtocolStep::close);
    }
}
