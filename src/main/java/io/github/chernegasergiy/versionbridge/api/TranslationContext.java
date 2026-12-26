package io.github.chernegasergiy.versionbridge.api;

import java.util.Collection;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;

public interface TranslationContext {
    int clientProtocol();

    int serverProtocol();

    /** Installs each side's item registry for packet decoding and encoding. */
    void serverItemDefinitions(Collection<ItemDefinition> definitions);
    void clientItemDefinitions(Collection<ItemDefinition> definitions);

    /** Strips entity metadata keys and flags not registered in the client codec. */
    void sanitizeEntityData(EntityDataMap metadata);

    /** A warning logged once per connection. */
    void warnOnce(String message);

    /** Disconnect the player with an explanation that this server cannot be played on. */
    void reject(String reason);

    /** Convert an old client's Login packet to the format accepted by a 1.26 server. */
    void upgradeLogin(LoginPacket login);
}
