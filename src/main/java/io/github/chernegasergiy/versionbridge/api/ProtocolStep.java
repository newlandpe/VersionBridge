package io.github.chernegasergiy.versionbridge.api;

import java.util.function.Consumer;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;

/**
 * Різниця між двома СУСІДНІМИ версіями. Формат полів перекладають кодеки,
 * тут лишається тільки зміна змісту. Крок може змінити пакет, відкинути його
 * (не викликати out), відкласти або породити кілька пакетів.
 * На кожне з'єднання створюється окремий екземпляр, тому стан тут дозволений.
 */
public interface ProtocolStep {

    /** Від сервера (новіша версія) до клієнта (старіша). */
    default void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        out.accept(packet);
    }

    /** Від клієнта (старіша версія) до сервера (новіша). */
    default void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        out.accept(packet);
    }

    /** Звільнити відкладені пакети. */
    default void close() {
    }
}
