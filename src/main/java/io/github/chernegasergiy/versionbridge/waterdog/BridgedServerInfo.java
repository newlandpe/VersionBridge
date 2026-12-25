package io.github.chernegasergiy.versionbridge.waterdog;

import dev.waterdog.waterdogpe.network.EventLoops;
import dev.waterdog.waterdogpe.network.RakNetInterface;
import dev.waterdog.waterdogpe.network.connection.TransportProfile;
import dev.waterdog.waterdogpe.network.connection.client.ClientConnection;
import dev.waterdog.waterdogpe.network.connection.codec.initializer.ProxiedClientSessionInitializer;
import dev.waterdog.waterdogpe.network.serverinfo.BedrockServerInfo;
import dev.waterdog.waterdogpe.player.ProxiedPlayer;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.Promise;
import java.net.InetSocketAddress;
import org.cloudburstmc.netty.channel.raknet.RakChannelFactory;
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption;

/** Clients before 1.19.30 speak RakNet 10, while server 1.26 accepts only 11. */
final class BridgedServerInfo extends BedrockServerInfo {
    private static final int RAKNET = 11;

    BridgedServerInfo(String name, InetSocketAddress address, InetSocketAddress publicAddress) {
        super(name, address, publicAddress);
    }

    @Override
    public Future<ClientConnection> createConnection(ProxiedPlayer player) {
        if (player.getProtocol().getRaknetVersion() >= RAKNET) {
            return super.createConnection(player);
        }
        var settings = player.getProxy().getNetworkSettings();
        var eventLoop = player.getProxy().getWorkerEventLoopGroup().next();
        Promise<ClientConnection> promise = eventLoop.newPromise();
        new Bootstrap()
                .channelFactory(RakChannelFactory.client(EventLoops.getChannelType().getDatagramChannel()))
                .group(eventLoop)
                .option(RakChannelOption.RAK_GUID, RakNetInterface.createRandomGUID())
                .option(RakChannelOption.RAK_PROTOCOL_VERSION, RAKNET)
                .option(RakChannelOption.RAK_ORDERING_CHANNELS, 1)
                .option(RakChannelOption.RAK_CONNECT_TIMEOUT, settings.getConnectTimeout() * 1000L)
                .option(RakChannelOption.RAK_SESSION_TIMEOUT, 10000L)
                .option(RakChannelOption.RAK_MTU, settings.getMaximumDownstreamMtu())
                .handler(new ProxiedClientSessionInitializer(player, this, promise) {
                    @Override
                    protected TransportProfile getTransportProfile() {
                        return TransportProfile.raknet(RAKNET);
                    }
                })
                .connect(getResolvedAddress())
                .addListener((ChannelFutureListener) (ChannelFuture future) -> {
                    if (!future.isSuccess()) {
                        promise.tryFailure(future.cause());
                        future.channel().close();
                    }
                });
        return promise;
    }
}
