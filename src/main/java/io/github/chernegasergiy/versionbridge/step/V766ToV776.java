package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.netty.util.ReferenceCountUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.ItemComponentPacket;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;

/** 1.21.50 ↔ 1.21.60: in 1.21.50 and older, items are sent in StartGame; in 1.21.60+, in ItemComponent. */
public final class V766ToV776 implements ProtocolStep {
    private static final int HOLD_LIMIT = 2048;

    private StartGamePacket startGame;
    private final List<BedrockPacket> held = new ArrayList<>();

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof StartGamePacket start) {
            if (startGame != null) {
                ReferenceCountUtil.release(startGame);
            }
            startGame = start;
            return;
        }
        if (startGame == null) {
            out.accept(packet);
            return;
        }
        if (packet instanceof ItemComponentPacket items) {
            context.serverItemDefinitions(items.getItems());
            startGame.setItemDefinitions(new ArrayList<>(items.getItems()));
            out.accept(startGame);
            startGame = null;
            ItemComponentPacket components = new ItemComponentPacket();
            items.getItems().stream()
                    .filter(item -> item.isComponentBased() && item.getComponentData() != null)
                    .forEach(components.getItems()::add);
            out.accept(components);
            held.forEach(out);
            held.clear();
        } else if (held.size() < HOLD_LIMIT) {
            held.add(packet);
        } else {
            context.warnOnce("Сервер не надіслав реєстр предметів після StartGame");
            ReferenceCountUtil.release(packet);
        }
    }

    @Override
    public void close() {
        if (startGame != null) {
            ReferenceCountUtil.release(startGame);
            startGame = null;
        }
        held.forEach(ReferenceCountUtil::release);
        held.clear();
    }
}
