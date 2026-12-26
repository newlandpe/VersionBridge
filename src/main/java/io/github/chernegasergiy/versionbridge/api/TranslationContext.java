package io.github.chernegasergiy.versionbridge.api;

import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import java.util.Collection;
import java.util.function.UnaryOperator;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ItemDescriptorWithCount;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;

public interface TranslationContext {
    int clientProtocol();

    int serverProtocol();

    /** Installs each side's item registry for packet decoding and encoding. */
    void serverItemDefinitions(Collection<ItemDefinition> definitions);
    void clientItemDefinitions(Collection<ItemDefinition> definitions);

    /** Installs the block mapping for read-time BlockDefinition translation. */
    void blockMapping(BlockMapping mapping);

    /** Installs item and ingredient remappers for codec-level write translation. */
    void itemRemappers(
            UnaryOperator<ItemData> toClient,
            UnaryOperator<ItemData> toServer,
            UnaryOperator<ItemDescriptorWithCount> ingredientToClient,
            UnaryOperator<ItemDescriptorWithCount> ingredientToServer
    );

    /** Strips entity metadata keys and flags not registered in the client codec. */
    void sanitizeEntityData(EntityDataMap metadata);

    /** A warning logged once per connection. */
    void warnOnce(String message);

    /** Disconnect the player with an explanation that this server cannot be played on. */
    void reject(String reason);

    /** Convert an old client's Login packet to the format accepted by a 1.26 server. */
    void upgradeLogin(LoginPacket login);
}
