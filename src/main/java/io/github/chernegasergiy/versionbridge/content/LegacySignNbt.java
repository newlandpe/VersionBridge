package io.github.chernegasergiy.versionbridge.content;

import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtType;

/** Converts 1.20+ FrontText sign NBT into the root Text layout expected by 1.19.x clients. */
public final class LegacySignNbt {
    private LegacySignNbt() {
    }

    public static NbtMap convert(NbtMap data) {
        if (data == null) {
            return null;
        }
        String id = data.getString("id", "");
        if ((!"Sign".equals(id) && !"HangingSign".equals(id))
                || !data.containsKey("FrontText", NbtType.COMPOUND)
                || data.containsKey("Text", NbtType.STRING)) {
            return data;
        }
        NbtMap front = data.getCompound("FrontText");
        return data.toBuilder()
                .putString("Text", front.getString("Text", ""))
                .putInt("SignTextColor", front.getInt("SignTextColor", -16777216))
                .putBoolean("IgnoreLighting", front.getBoolean("IgnoreLighting", false))
                .build();
    }
}
