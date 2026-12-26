package io.github.chernegasergiy.versionbridge.waterdog;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.waterdog.waterdogpe.network.protocol.user.HandshakeUtils;
import dev.waterdog.waterdogpe.network.protocol.user.LoginData;
import java.util.Objects;
import java.util.function.Consumer;
import org.cloudburstmc.protocol.bedrock.data.auth.AuthType;
import org.cloudburstmc.protocol.bedrock.data.auth.TokenPayload;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;

/**
 * Clients 1.19 and 1.20 give the proxy only a certificate chain, while server 1.26 reads a token
 * and requires all client data fields. We sign with the proxy key, so encryption keeps working.
 */
final class LoginUpgrade implements Consumer<LoginPacket> {
    private static final String[] STRINGS = {"ArmSize", "CapeData", "CapeId", "DeviceId", "DeviceModel",
            "GameVersion", "LanguageCode", "PlatformOfflineId", "PlatformOnlineId", "ProfileHash", "SelfSignedId",
            "ServerAddress", "SkinAnimationData", "SkinColor", "SkinData", "SkinGeometryData",
            "SkinGeometryDataEngineVersion", "SkinId", "SkinResourcePatch", "ThirdPartyName"};
    private static final String[] INTS = {"CapeImageHeight", "CapeImageWidth", "ClientEditorConnectionIntent",
            "ClientRandomId", "CurrentInputMode", "DefaultInputMode", "DeviceOS", "GraphicsMode", "GuiScale",
            "MaxViewDistance", "MemoryTier", "PlatformType", "SkinImageHeight", "SkinImageWidth", "UIProfile"};
    private static final String[] FLAGS = {"CapeOnClassicSkin", "ClientIsEditorCapable",
            "CompatibleWithClientSideChunkGen", "FilterProfanity", "PersonaSkin", "PremiumSkin", "TrustedSkin"};
    private static final String[] LISTS = {"AnimatedImageData", "PersonaPieces", "PieceTintColors"};

    private final LoginData data;

    LoginUpgrade(LoginData data) {
        this.data = data;
    }

    @Override
    public void accept(LoginPacket login) {
        var token = HandshakeUtils.createClientDataToken(data.getKeyPair(), data.getDisplayName(),
                Objects.requireNonNullElse(data.getXuid(), ""), data.getUuid(),
                Objects.requireNonNullElse(data.getMinecraftId(), ""));
        login.setAuthPayload(new TokenPayload(token.serialize(), AuthType.SELF_SIGNED));

        JsonObject client = data.getClientData().deepCopy();
        for (String key : STRINGS) if (!client.has(key)) client.addProperty(key, key.equals("ArmSize") ? "wide" : "");
        for (String key : INTS) if (!client.has(key)) client.addProperty(key, 0);
        for (String key : FLAGS) if (!client.has(key)) client.addProperty(key, false);
        for (String key : LISTS) if (!client.has(key)) client.add(key, new JsonArray());
        JsonElement armSize = client.get("ArmSize");
        if (armSize == null || !armSize.isJsonPrimitive() || !armSize.getAsJsonPrimitive().isString()) {
            client.addProperty("ArmSize", "wide");
        } else {
            String value = armSize.getAsString();
            if (!value.equals("wide") && !value.equals("slim")) {
                client.addProperty("ArmSize", "wide");
            }
        }
        login.setClientJwt(HandshakeUtils.encodeJWT(data.getKeyPair(), client).serialize());
    }
}
