package io.github.chernegasergiy.versionbridge.waterdog;

import com.google.gson.JsonObject;
import com.nimbusds.jwt.SignedJWT;
import dev.waterdog.waterdogpe.network.protocol.ProtocolVersion;
import dev.waterdog.waterdogpe.network.protocol.user.HandshakeUtils;
import dev.waterdog.waterdogpe.network.protocol.user.LoginData;
import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.github.chernegasergiy.versionbridge.core.TranslationSession;
import io.github.chernegasergiy.versionbridge.core.Versions;
import io.netty.buffer.ByteBufAllocator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.EncodingSettings;
import org.cloudburstmc.protocol.bedrock.data.auth.TokenPayload;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.cloudburstmc.protocol.common.util.VarInts;

/** Логін і таблиці блоків для кожного протоколу клієнта, який знає проксі. */
public class AllVersionsTest {
    public static void main(String[] args) throws Exception {
        var generator = java.security.KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp384r1"));
        var keys = generator.generateKeyPair();
        int failures = 0;
        for (ProtocolVersion version : ProtocolVersion.values()) {
            int protocol = version.getProtocol();
            if (protocol < 527 || protocol > 671) continue;
            try {
                login(version, keys);
                blocks(protocol);
                changedFormats(version);
                System.out.println("OK   " + protocol + " login, blocks, player list, scoreboard, biomes");
            } catch (Throwable e) {
                failures++;
                System.out.println("FAIL " + protocol + " " + e);
            }
        }
        System.exit(failures == 0 ? 0 : 1);
    }

    static void login(ProtocolVersion version, java.security.KeyPair keys) throws Exception {
        var clientData = new JsonObject();
        clientData.addProperty("GameVersion", version.getMinecraftVersion());
        // Як у проксі для старого клієнта: лише ланцюжок сертифікатів і без xuid.
        var data = LoginData.builder().displayName("Player").uuid(UUID.randomUUID()).xuid("")
                .protocol(version).keyPair(keys).clientData(clientData).shouldSendCertificateChain(true).build();
        var session = new TranslationSession(version.getCodec(), ProtocolVersion.MINECRAFT_PE_1_26_60.getCodec(),
                Versions.steps(version.getProtocol(), 2225).orElseThrow(), System.out::println);
        session.loginUpgrader(new LoginUpgrade(data));
        var out = session.serverbound(BedrockPacketWrapper.create(1, 0, 0, data.rebuildLoginPacket(), null),
                ByteBufAllocator.DEFAULT);
        require(out.size() == 1, "Login відкинуто");

        BedrockCodec server = ProtocolVersion.MINECRAFT_PE_1_26_60.getCodec();
        var helper = server.createHelper();
        helper.setEncodingSettings(EncodingSettings.UNLIMITED);
        var buf = out.get(0).getPacketBuffer().retainedSlice();
        VarInts.readUnsignedInt(buf);
        var login = (LoginPacket) server.tryDecode(helper, buf, out.get(0).getPacketId(),
                org.cloudburstmc.protocol.bedrock.data.PacketRecipient.SERVER);
        buf.release();
        require(login.getProtocolVersion() == 2225, "протокол " + login.getProtocolVersion());
        var publicKey = (ECPublicKey) keys.getPublic();
        var token = SignedJWT.parse(((TokenPayload) login.getAuthPayload()).getToken());
        require(HandshakeUtils.verifyJwt(token, publicKey), "підпис токена");
        for (String claim : new String[]{"cpk", "leguuid", "xname", "mid", "aud"}) {
            require(token.getJWTClaimsSet().getClaim(claim) != null, "немає " + claim);
        }
        var client = SignedJWT.parse(login.getClientJwt());
        require(HandshakeUtils.verifyJwt(client, publicKey), "підпис даних клієнта");
        require(client.getJWTClaimsSet().getClaim("MemoryTier") != null, "немає MemoryTier");
        require(version.getMinecraftVersion().equals(client.getJWTClaimsSet().getClaim("GameVersion")),
                "наявне поле перезаписано");
    }

    static void blocks(int protocol) {
        var mapping = BlockMapping.forProtocol(protocol);
        int air = (int) 3690217760L;
        require(mapping.toClient(air) != mapping.toClient(12345), "повітря без відповідника");
        require(mapping.toServer(mapping.toClient(air)) == air, "повітря не повертається назад");
    }

    /** Формати, які сервер 1.26 кодує інакше: пакет має дійти до старого клієнта. */
    static void changedFormats(ProtocolVersion version) {
        var session = new TranslationSession(version.getCodec(), ProtocolVersion.MINECRAFT_PE_1_26_60.getCodec(),
                Versions.steps(version.getProtocol(), 2225).orElseThrow(), System.out::println);

        var list = new PlayerListPacket();
        var entry = new PlayerListPacket.Entry(UUID.randomUUID());
        entry.setAction(PlayerListPacket.Action.REMOVE);
        list.getEntries().add(entry);
        require(send(session, list) == 1, "список гравців");

        var score = new SetScorePacket();
        score.getInfos().add(new org.cloudburstmc.protocol.bedrock.data.ScoreInfo(1, "kills", 5, "Player"));
        require(send(session, score) == 1, "скорборд");

        var biomes = new BiomeDefinitionListPacket();
        biomes.setBiomes(new org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitions(new HashMap<>()));
        require(send(session, biomes) == 1, "біоми");
    }

    static int send(TranslationSession session, BedrockPacket packet) {
        var out = session.clientbound(BedrockPacketWrapper.create(0, 0, 0, packet, null), ByteBufAllocator.DEFAULT);
        out.forEach(BedrockPacketWrapper::release);
        return out.size();
    }

    static void require(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
