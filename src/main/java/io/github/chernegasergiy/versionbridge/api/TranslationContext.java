package io.github.chernegasergiy.versionbridge.api;

import java.util.Collection;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;

public interface TranslationContext {
    int clientProtocol();

    int serverProtocol();

    /** Реєстр предметів сервера потрібен обом кодекам. */
    void itemDefinitions(Collection<ItemDefinition> definitions);

    /** Попередження, яке пишеться в лог один раз за з'єднання. */
    void warnOnce(String message);

    /** Відключити гравця з поясненням: з цим сервером грати неможливо. */
    void reject(String reason);

    /** Привести Login старого клієнта до формату, який приймає сервер 1.26. */
    void upgradeLogin(LoginPacket login);
}
