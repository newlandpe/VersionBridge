package io.github.chernegasergiy.versionbridge.api;

import java.util.Collection;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;

public interface TranslationContext {
    int clientProtocol();

    int serverProtocol();

    /** Both codecs need the server's item registry. */
    void itemDefinitions(Collection<ItemDefinition> definitions);

    /** A warning logged once per connection. */
    void warnOnce(String message);

    /** Disconnect the player with an explanation that this server cannot be played on. */
    void reject(String reason);

    /** Convert an old client's Login packet to the format accepted by a 1.26 server. */
    void upgradeLogin(LoginPacket login);
}
