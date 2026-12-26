package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.netty.util.ReferenceCountUtil;
import java.util.function.Consumer;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.data.AuthoritativeMovementMode;
import org.cloudburstmc.protocol.bedrock.data.ClientPlayMode;
import org.cloudburstmc.protocol.bedrock.data.InputInteractionModel;
import org.cloudburstmc.protocol.bedrock.packet.AdventureSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.ChatPacket;
import org.cloudburstmc.protocol.bedrock.packet.ItemComponentPacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestChunkRadiusPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;

/** 1.26.60 ↔ 1.26.70 (also the entry/exit point to a 1.26.70 server for all older clients). */
public final class V2225ToV2259 implements ProtocolStep {
    private boolean rejected;
    private Integer lastLegacyChunkRadius;

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (rejected) {
            ReferenceCountUtil.release(packet);
            return;
        }
        if (packet instanceof StartGamePacket start) {
            lastLegacyChunkRadius = null;
            if (!start.isBlockNetworkIdsHashed()) {
                rejected = true;
                context.reject("This server does not support your Minecraft version: "
                        + "hashed block IDs (blockNetworkIdsHashed) are disabled.");
                return;
            }
            // New servers accept only server-authoritative movement (PlayerAuthInput).
            start.setAuthoritativeMovementMode(AuthoritativeMovementMode.SERVER);
            // Without this, the client does not send block-breaking actions in PlayerAuthInput.
            start.setServerAuthoritativeBlockBreaking(true);
        } else if (packet instanceof ItemComponentPacket items) {
            // Both codecs need the server item registry for all versions 527..2225.
            context.serverItemDefinitions(items.getItems());
        } else if (packet instanceof ChatPacket chat) {
            TextPacket text = convertChat(chat);
            if (text != null) {
                out.accept(text);
            }
            return;
        }
        out.accept(packet);
    }

    @Override
    public void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof AdventureSettingsPacket && context.clientProtocol() < 582) {
            // Legacy clients may echo this clientbound settings packet; modern servers reject it as unknown.
            return;
        } else if (packet instanceof RequestNetworkSettingsPacket request) {
            request.setProtocolVersion(context.serverProtocol());
        } else if (packet instanceof LoginPacket login) {
            login.setProtocolVersion(context.serverProtocol());
            // Update authentication and fill required clientData fields for server 1.26.70.
            context.upgradeLogin(login);
        } else if (packet instanceof RequestChunkRadiusPacket radius) {
            // 1.18.0 clients can resend the same radius hundreds of times per second after
            // receiving ChunkRadiusUpdated. Forward only changes; the backend rate-limits the echo.
            if (context.clientProtocol() < 582) {
                int requestedRadius = radius.getRadius();
                if (lastLegacyChunkRadius != null && lastLegacyChunkRadius == requestedRadius) return;
                lastLegacyChunkRadius = requestedRadius;
            }
            if (radius.getMaxRadius() == 0) {
                radius.setMaxRadius(radius.getRadius()); // field added in 1.19.80
            }
        } else if (packet instanceof PlayerAuthInputPacket input) {
            if (input.getPlayMode() == null) input.setPlayMode(ClientPlayMode.NORMAL);
            if (input.getInputInteractionModel() == null) input.setInputInteractionModel(InputInteractionModel.CROSSHAIR);
            // Fields unknown to older clients.
            Vector2f motion = input.getMotion() == null ? Vector2f.ZERO : input.getMotion();
            if (input.getInteractRotation() == null) input.setInteractRotation(Vector2f.ZERO);
            if (input.getAnalogMoveVector() == null) input.setAnalogMoveVector(motion);
            if (input.getRawMoveVector() == null) input.setRawMoveVector(motion);
            if (input.getCameraOrientation() == null) input.setCameraOrientation(Vector3f.ZERO);
        }
        out.accept(packet);
    }

    private static TextPacket convertChat(ChatPacket chat) {
        ChatPacket.SignedChat signed = chat.getSignedChat();
        if (signed == null) {
            return null;
        }
        String message = signed.getRedactedText();
        if (message == null || message.isEmpty()) {
            message = signed.getScanText();
        }
        if (message == null || message.isEmpty()) {
            return null;
        }
        String author = signed.getAuthorName() == null ? "" : signed.getAuthorName();
        TextPacket text = new TextPacket();
        text.setType(author.isEmpty() ? TextPacket.Type.RAW : TextPacket.Type.CHAT);
        text.setSourceName(author);
        text.setMessage(message);
        text.setNeedsTranslation(false);
        text.setXuid("");
        text.setPlatformChatId("");
        return text;
    }
}
