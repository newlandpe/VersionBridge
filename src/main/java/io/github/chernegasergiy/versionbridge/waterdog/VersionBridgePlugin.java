package io.github.chernegasergiy.versionbridge.waterdog;

import dev.waterdog.waterdogpe.event.Event;
import dev.waterdog.waterdogpe.event.EventManager;
import dev.waterdog.waterdogpe.event.defaults.*;
import dev.waterdog.waterdogpe.network.connection.client.BedrockClientConnection;
import dev.waterdog.waterdogpe.network.connection.codec.packet.BedrockPacketCodec;
import dev.waterdog.waterdogpe.network.protocol.ProtocolVersion;
import dev.waterdog.waterdogpe.network.serverinfo.AutoServerInfo;
import dev.waterdog.waterdogpe.network.serverinfo.BedrockServerInfo;
import dev.waterdog.waterdogpe.network.serverinfo.ServerInfo;
import java.util.ArrayList;
import dev.waterdog.waterdogpe.player.ProxiedPlayer;
import dev.waterdog.waterdogpe.plugin.Plugin;
import io.github.chernegasergiy.versionbridge.core.TranslationSession;
import io.github.chernegasergiy.versionbridge.core.Versions;
import org.cloudburstmc.protocol.bedrock.data.command.CommandOriginData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandOriginType;
import org.cloudburstmc.protocol.bedrock.packet.CommandRequestPacket;
import java.util.UUID;

public final class VersionBridgePlugin extends Plugin {
    @Override
    public void onEnable() {
        wrapServers();
        prewarmEventManager();
        getProxy().getEventManager().subscribe(ServerConnectedEvent.class, this::onConnected);
        getProxy().getEventManager().subscribe(DispatchCommandEvent.class, this::onDispatchCommand);
        getLogger().info("VersionBridge: clients 1.18.0-1.26.60 -> servers 1.26.70");
    }

    /**
     * WaterdogPE's EventManager stores handlers in a non-thread-safe fastutil Object2ObjectOpenHashMap
     * populated lazily via computeIfAbsent from Netty worker threads. Pre-registering all built-in
     * concrete events on the main thread prevents concurrent rehash corruption during transfers/chat.
     */
    private void prewarmEventManager() {
        EventManager events = getProxy().getEventManager();
        prewarm(events, DispatchCommandEvent.class);
        prewarm(events, FastTransferRequestEvent.class);
        prewarm(events, IncompatibleProtocolEvent.class);
        prewarm(events, InitialServerConnectedEvent.class);
        prewarm(events, InitialServerDeterminedEvent.class);
        prewarm(events, NetherNetProbeEvent.class);
        prewarm(events, NetherNetSignalingEvent.class);
        prewarm(events, NetworkRegisterEvent.class);
        prewarm(events, PlayerAuthenticatedEvent.class);
        prewarm(events, PlayerChatEvent.class);
        prewarm(events, PlayerDisconnectedEvent.class);
        prewarm(events, PlayerLoginEvent.class);
        prewarm(events, PlayerPermissionCheckEvent.class);
        prewarm(events, PlayerResourcePackApplyEvent.class);
        prewarm(events, PlayerResourcePackInfoSendEvent.class);
        prewarm(events, PostTransferCompleteEvent.class);
        prewarm(events, PreClientDataSetEvent.class);
        prewarm(events, ProxyPingEvent.class);
        prewarm(events, ProxyQueryEvent.class);
        prewarm(events, ProxyStartEvent.class);
        prewarm(events, ResourcePacksRebuildEvent.class);
        prewarm(events, ServerConnectedEvent.class);
        prewarm(events, ServerPreConnectEvent.class);
        prewarm(events, ServerTransferEvent.class);
        prewarm(events, ServerTransferFailedEvent.class);
        prewarm(events, ServerTransferRequestEvent.class);
        prewarm(events, TransferCompleteEvent.class);
    }

    private static <T extends Event> void prewarm(EventManager events, Class<T> eventClass) {
        events.subscribe(eventClass, ignored -> {});
    }

    private void onDispatchCommand(DispatchCommandEvent event) {
        if (event.getResolvedCommand() != null || !(event.getSender() instanceof ProxiedPlayer player)) return;
        if (player.getProtocol().getProtocol() >= ProtocolVersion.MINECRAFT_PE_1_26_70.getProtocol()) return;
        var downstream = player.getDownstreamConnection();
        if (downstream == null || !downstream.isConnected()) return;

        StringBuilder command = new StringBuilder("/").append(event.getAlias());
        for (String argument : event.getArgs()) command.append(' ').append(argument);
        CommandRequestPacket packet = new CommandRequestPacket();
        packet.setCommand(command.toString());
        packet.setCommandOriginData(new CommandOriginData(CommandOriginType.PLAYER,
                UUID.randomUUID(), "", 0));
        packet.setInternal(false);
        packet.setVersion(0);
        downstream.sendPacket(packet);
        event.setConsumeState(DispatchCommandEvent.ConsumeState.CONSUME);
    }

    /** Replace servers from config.yml with ones that support RakNet 11 for older clients. */
    private void wrapServers() {
        for (ServerInfo server : new ArrayList<>(getProxy().getServers())) {
            // config.yml entries are AutoServerInfo on current WaterdogPE builds.
            if (server.getClass() == AutoServerInfo.class || server.getClass() == BedrockServerInfo.class) {
                getProxy().removeServerInfo(server.getServerName());
                getProxy().registerServerInfo(new BridgedServerInfo(
                        server.getServerName(), server.getAddress(), server.getPublicAddress()));
            }
        }
    }

    private void onConnected(ServerConnectedEvent event) {
        ProxiedPlayer player = event.getPlayer();
        ProtocolVersion client = player.getProtocol();
        ProtocolVersion server = ProtocolVersion.MINECRAFT_PE_1_26_70;
        if (client.getProtocol() >= server.getProtocol()
                || !(event.getConnection() instanceof BedrockClientConnection connection)) {
            return;
        }
        var path = Versions.steps(client.getProtocol(), server.getProtocol());
        if (path.isEmpty()) {
            getLogger().warn("No translation path for {} ({})", client.getMinecraftVersion(), player.getName());
            return;
        }
        // WaterdogPE may expose a runtime codec with no packet definitions; translate with the built-in codec table.
        var session = new TranslationSession(client.getDefaultCodec(), server.getDefaultCodec(), path.get(),
                message -> getLogger().warn("[{}] {}", player.getName(), message),
                reason -> {
                    getLogger().warn("[{}] disconnected: {}", player.getName(), reason);
                    // Do not disconnect in the middle of processing a batch.
                    connection.getChannel().eventLoop().execute(() -> player.disconnect(reason));
                });
        session.loginUpgrader(new LoginUpgrade(player.getLoginData()));
        connection.getChannel().pipeline().addAfter(BedrockPacketCodec.NAME, "version-bridge",
                new BridgeHandler(session));
    }
}
