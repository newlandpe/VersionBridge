package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import java.util.function.Consumer;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;

/** 1.26.30 ↔ 1.26.40: PlayerList і SetScore перейшли з пакетної дії на дію в кожному записі. */
public final class V1001ToV2168 implements ProtocolStep {

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        for (BedrockPacket converted : LegacyFormats.convert(packet)) {
            out.accept(converted);
        }
    }
}
