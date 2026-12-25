package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.netty.util.ReferenceCountUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.data.AuthoritativeMovementMode;
import org.cloudburstmc.protocol.bedrock.data.ClientPlayMode;
import org.cloudburstmc.protocol.bedrock.data.InputInteractionModel;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** 1.20.80 (і все, що приведене до неї) ↔ 1.26.60. */
public final class V671ToV2225 implements ProtocolStep {
    private static final int HOLD_LIMIT = 2048;

    private StartGamePacket startGame;
    private boolean rejected;
    private final List<BedrockPacket> held = new ArrayList<>();

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        for (BedrockPacket converted : LegacyFormats.convert(packet)) {
            deliver(converted, context, out);
        }
    }

    private void deliver(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (rejected) {
            ReferenceCountUtil.release(packet);
            return;
        }
        if (packet instanceof StartGamePacket start) {
            if (!start.isBlockNetworkIdsHashed()) {
                rejected = true;
                context.reject("Цей сервер не підтримує вашу версію Minecraft: "
                        + "на ньому вимкнено хешовані ID блоків (blockNetworkIdsHashed).");
                return;
            }
            // Нові сервери приймають лише серверний рух (PlayerAuthInput).
            start.setAuthoritativeMovementMode(AuthoritativeMovementMode.SERVER);
            // Без цього клієнт не надсилає дії ламання в PlayerAuthInput.
            start.setServerAuthoritativeBlockBreaking(true);
            // У 1.20 предмети їдуть у StartGame, у 1.26 — окремим пакетом після нього.
            startGame = start;
            return;
        }
        if (startGame == null) {
            out.accept(packet);
            return;
        }
        if (packet instanceof ItemComponentPacket items) {
            context.itemDefinitions(items.getItems());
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
    public void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof RequestNetworkSettingsPacket request) {
            request.setProtocolVersion(context.serverProtocol());
        } else if (packet instanceof LoginPacket login) {
            login.setProtocolVersion(context.serverProtocol());
            // Ланцюжок сертифікатів сервер 1.26 не читає: потрібен токен і повні дані клієнта.
            context.upgradeLogin(login);
        } else if (packet instanceof RequestChunkRadiusPacket radius && radius.getMaxRadius() == 0) {
            radius.setMaxRadius(radius.getRadius()); // поле з'явилося в 1.19.80
        } else if (packet instanceof PlayerAuthInputPacket input) {
            if (input.getPlayMode() == null) input.setPlayMode(ClientPlayMode.NORMAL);
            if (input.getInputInteractionModel() == null) input.setInputInteractionModel(InputInteractionModel.CROSSHAIR);
            // Поля, яких клієнт 1.20 не знає.
            Vector2f motion = input.getMotion() == null ? Vector2f.ZERO : input.getMotion();
            if (input.getInteractRotation() == null) input.setInteractRotation(Vector2f.ZERO);
            if (input.getAnalogMoveVector() == null) input.setAnalogMoveVector(motion);
            if (input.getRawMoveVector() == null) input.setRawMoveVector(motion);
            if (input.getCameraOrientation() == null) input.setCameraOrientation(Vector3f.ZERO);
        }
        out.accept(packet);
    }

    @Override
    public void close() {
        held.forEach(ReferenceCountUtil::release);
        held.clear();
    }
}
