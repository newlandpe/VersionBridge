package io.github.chernegasergiy.versionbridge.step;

import org.cloudburstmc.protocol.bedrock.data.skin.SerializedSkin;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** Rewrites skin fields that older clients cannot load. */
final class SkinNormalizer {
    @SuppressWarnings("deprecation")
    static void normalizePlayerListSkins(PlayerListPacket list) {
        for (PlayerListPacket.Entry entry : list.getEntries()) {
            SerializedSkin skin = entry.getSkin();
            if (skin == null) continue;
            if (skin.isTrusted()) {
                entry.setTrustedSkin(true);
            }
            SerializedSkin normalized = normalizeSkin(skin);
            if (normalized != skin) {
                entry.setSkin(normalized);
            }
        }
    }

    @SuppressWarnings("deprecation")
    static void normalizePlayerSkin(PlayerSkinPacket packet) {
        SerializedSkin skin = packet.getSkin();
        if (skin == null) return;
        if (skin.isTrusted()) {
            packet.setTrustedSkin(true);
        }
        SerializedSkin normalized = normalizeSkin(skin);
        if (normalized != skin) {
            packet.setSkin(normalized);
        }
    }

    private static SerializedSkin normalizeSkin(SerializedSkin skin) {
        String engineVer = skin.getGeometryDataEngineVersion();
        boolean needsEngineVer = engineVer != null && !engineVer.isEmpty()
                && !engineVer.equals("1.16.0") && !engineVer.equals("0.0.0");
        String geom = skin.getGeometryData();
        boolean needsGeom = geom != null && "{}".equals(geom.trim());
        if (!needsEngineVer && !needsGeom) {
            return skin;
        }
        SerializedSkin.Builder builder = skin.toBuilder();
        if (needsEngineVer) {
            builder.geometryDataEngineVersion("1.16.0");
        }
        if (needsGeom) {
            builder.geometryData("null");
        }
        return builder.build();
    }
}
