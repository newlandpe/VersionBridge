package io.github.chernegasergiy.versionbridge.core;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.util.ReferenceCountUtil;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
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

/** Translation state for one proxy → server connection. Independent of WaterdogPE. */
public final class TranslationSession implements TranslationContext, AutoCloseable {
    private final BedrockCodec clientCodec;
    private final BedrockCodec serverCodec;
    private final BedrockCodecHelper rawClientHelper;
    private final BedrockCodecHelper rawServerHelper;
    private final BedrockCodecHelper clientReadHelper;
    private final BedrockCodecHelper serverReadHelper;
    private final BedrockCodecHelper clientWriteHelper;
    private final BedrockCodecHelper serverWriteHelper;
    private final EntityDataSanitizer entityDataSanitizer;
    private final RawPassthrough passthrough;
    private final PacketDecoder decoder;
    private final PacketEncoder encoder;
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
    private final WarningLog warnings;

    public TranslationSession(BedrockCodec clientCodec, BedrockCodec serverCodec,
                              List<ProtocolStep> steps, Consumer<String> logger) {
        this(clientCodec, serverCodec, steps, logger, logger);
    }

    public TranslationSession(BedrockCodec clientCodec, BedrockCodec serverCodec, List<ProtocolStep> steps,
                              Consumer<String> logger, Consumer<String> rejecter) {
        this.rejecter = rejecter;
        this.clientCodec = clientCodec;
        this.serverCodec = serverCodec;
        this.rawClientHelper = DefinitionRegistries.newHelper(clientCodec);
        this.rawServerHelper = DefinitionRegistries.newHelper(serverCodec);
        this.clientReadHelper = DefinitionRegistries.newHelper(clientCodec);
        this.serverReadHelper = DefinitionRegistries.newHelper(serverCodec);
        this.entityDataSanitizer = EntityDataSanitizer.forHelper(rawClientHelper);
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
        this.warnings = new WarningLog(logger);
        this.passthrough = new RawPassthrough(clientCodec, serverCodec);
        this.decoder = new PacketDecoder(this::warnOnce);
        this.encoder = new PacketEncoder(clientCodec, serverCodec, clientWriteHelper, serverWriteHelper,
                warnings, () -> passthroughReady = true);
    }

    boolean canPassthrough(int packetId, boolean toClient) {
        return passthroughReady && !trace && passthrough.allows(packetId, toClient);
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
        return encoder.write(request, false, 0, 0, alloc);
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
            BedrockPacket packet = decoder.read(wrapper, from, rawFromHelper, fromHelper, fallback, fallbackHelper, recipient, alloc);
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
                PacketTrace.log(packet, packets, toClient, logger);
            }
            writing = true;
            for (; writeIndex < packets.size(); writeIndex++) {
                BedrockPacketWrapper written = encoder.write(packets.get(writeIndex), toClient, sender, target, alloc);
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
                    PacketEncoder.releaseIfLive(p);
                }
            }
        }
        if (next != null) {
            for (BedrockPacket p : next) {
                if (p != null && seen.add(p)) {
                    PacketEncoder.releaseIfLive(p);
                }
            }
        }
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
        DefinitionRegistry<ItemDefinition> registry = DefinitionRegistries.itemRegistry(definitions);
        rawServerHelper.setItemDefinitions(registry);
        serverReadHelper.setItemDefinitions(registry);
    }

    @Override
    public void clientItemDefinitions(Collection<ItemDefinition> definitions) {
        DefinitionRegistry<ItemDefinition> registry = DefinitionRegistries.itemRegistry(definitions);
        rawClientHelper.setItemDefinitions(registry);
        clientReadHelper.setItemDefinitions(registry);
    }

    @Override
    public void blockMapping(BlockMapping mapping) {
        if (mapping == null) {
            return;
        }
        serverReadHelper.setBlockDefinitions(DefinitionRegistries.registry(new HashMap<>(),
                serverHash -> serverHash == 0
                        ? new TranslatedBlockDefinition(0, true)
                        : new TranslatedBlockDefinition(mapping.toClient(serverHash), mapping.knows(serverHash))));
        clientReadHelper.setBlockDefinitions(DefinitionRegistries.registry(new HashMap<>(),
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
        warnings.once(message);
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
