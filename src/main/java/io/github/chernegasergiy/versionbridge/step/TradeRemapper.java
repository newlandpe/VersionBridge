package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.content.ItemRenames;
import java.util.ArrayList;
import java.util.List;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtType;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** Drops villager offers the client cannot display and renames the rest. */
final class TradeRemapper {
    private final ItemTable table;

    TradeRemapper(ItemTable table) {
        this.table = table;
    }

    void filterTradeOffers(UpdateTradePacket trade) {
        if (!table.hasItemList() || trade.getOffers() == null
                || !trade.getOffers().containsKey("Recipes", NbtType.LIST)) return;
        List<NbtMap> recipes = trade.getOffers().getList("Recipes", NbtType.COMPOUND);
        List<NbtMap> kept = new ArrayList<>(recipes.size());
        boolean changed = false;
        for (NbtMap recipe : recipes) {
            if (!isKnownTradeItem(recipe, "buyA")
                    || !isKnownTradeItem(recipe, "buyB")
                    || !isKnownTradeItem(recipe, "sell")) {
                changed = true;
                continue;
            }
            NbtMap mapped = recipe;
            for (String key : new String[]{"buyA", "buyB", "sell"}) {
                if (!mapped.containsKey(key, NbtType.COMPOUND)) continue;
                NbtMap item = mapped.getCompound(key);
                NbtMap legacy = toLegacyTradeItem(item, table.renames());
                if (legacy != item) {
                    mapped = mapped.toBuilder().putCompound(key, legacy).build();
                    changed = true;
                }
            }
            kept.add(mapped);
        }
        if (changed) {
            trade.setOffers(trade.getOffers().toBuilder()
                    .putList("Recipes", NbtType.COMPOUND, kept).build());
        }
    }

    private boolean isKnownTradeItem(NbtMap recipe, String key) {
        if (!recipe.containsKey(key, NbtType.COMPOUND)) return true;
        NbtMap item = recipe.getCompound(key);
        String name = item.getString("Name", "");
        return name.isEmpty() || table.isKnown(name) || table.renames().toClient(name) != null;
    }

    /** Returns the same instance if the item was not renamed. */
    static NbtMap toLegacyTradeItem(NbtMap item, ItemRenames renames) {
        ItemRenames.Alias alias = renames.toClient(item.getString("Name", ""));
        if (alias == null) return item;
        var builder = item.toBuilder();
        builder.put("Name", alias.name());
        builder.putShort("Damage", (short) alias.applyTo(item.getShort("Damage")));
        // The block state carries the new name; the legacy client resolves the block from name and meta.
        builder.remove("Block");
        return builder.build();
    }
}
