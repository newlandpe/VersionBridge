package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.github.chernegasergiy.versionbridge.content.ItemRenames;
import io.github.chernegasergiy.versionbridge.content.KnownContent;
import io.github.chernegasergiy.versionbridge.core.TranslatedBlockDefinition;
import java.util.List;
import java.util.function.UnaryOperator;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtMapBuilder;
import org.cloudburstmc.nbt.NbtType;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleBlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.DefaultDescriptor;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ItemDescriptorWithCount;

/** Translates item stacks and recipe ingredients between the server and client registries. */
final class ItemTranslator {
    private final ItemTable table;
    private BlockMapping mapping;
    private KnownContent blocks;

    ItemTranslator(ItemTable table) {
        this.table = table;
    }

    void reset(BlockMapping mapping, KnownContent blocks) {
        this.mapping = mapping;
        this.blocks = blocks;
    }

    ItemData toClient(ItemData item) {
        if (item == null || item.getDefinition() == null || item.getDefinition().getRuntimeId() == 0) {
            return item;
        }
        if (table.isTranslated(item.getDefinition())) return item;
        String identifier = item.getDefinition().getIdentifier();
        ItemRenames.Alias alias = table.renames().toClient(identifier);
        if (!table.isKnown(identifier)
                && (alias == null || table.clientItem(identifier) == null)) {
            return unknownSlotPlaceholder(item, identifier);
        }
        if (alias != null && alias.applyTo(item.getDamage()) != item.getDamage()) {
            item = item.toBuilder().damage(alias.applyTo(item.getDamage())).build();
        }
        ItemDefinition targetDefinition = table.clientItem(identifier);
        if (targetDefinition != null) {
            item = item.toBuilder().definition(targetDefinition).build();
        }
        BlockDefinition block = item.getBlockDefinition();
        // 0 means "the item is not a block".
        if (mapping == null || block == null || block.getRuntimeId() == 0) return item;
        if (block instanceof TranslatedBlockDefinition translated) {
            return translated.known() ? item : unknownSlotPlaceholder(item, identifier);
        }
        if (!mapping.knows(block.getRuntimeId())) return unknownSlotPlaceholder(item, identifier);
        return withBlock(item, mapping::toClient);
    }

    ItemData toServer(ItemData item) {
        if (item == null || item.getDefinition() == null) return item;
        String clientName = item.getDefinition().getIdentifier();
        boolean split = table.renames().splitToServer(clientName, item.getDamage()) != null;
        ItemDefinition serverDefinition = table.serverItem(table.serverName(clientName, item.getDamage()));
        if (split && serverDefinition != null) {
            item = item.toBuilder().damage(0).build();
        }
        if (serverDefinition == null && !table.isKnown(item.getDefinition().getIdentifier())) {
            return ItemData.AIR;
        }
        if (serverDefinition != null && serverDefinition.getRuntimeId() != item.getDefinition().getRuntimeId()) {
            item = item.toBuilder().definition(serverDefinition).build();
        }
        BlockDefinition block = item.getBlockDefinition();
        String serverName = serverDefinition != null ? serverDefinition.getIdentifier() : clientName;
        if (block != null && block.getRuntimeId() != 0 && blocks != null
                && !blocks.contains(clientName) && !blocks.contains(serverName)) {
            item = item.toBuilder().blockDefinition(null).build();
            block = null;
        }
        if (mapping == null || block == null || block.getRuntimeId() == 0
                || block instanceof TranslatedBlockDefinition) {
            return item;
        }
        return withBlock(item, mapping::toServer);
    }

    private ItemData unknownSlotPlaceholder(ItemData item, String identifier) {
        if (!item.isUsingNetId() || item.getNetId() == 0) {
            return ItemData.AIR;
        }
        ItemDefinition paper = table.clientItem("minecraft:paper");
        if (paper == null) {
            return ItemData.AIR;
        }
        String label = (identifier != null && !identifier.isEmpty()) ? identifier : "unknown";
        NbtMap existingTag = item.getTag();
        NbtMap existingDisplay = existingTag != null ? existingTag.getCompound("display", NbtMap.EMPTY) : NbtMap.EMPTY;
        String customName = existingDisplay.getString("Name", "");
        NbtMapBuilder displayBuilder = NbtMap.builder();
        if (!customName.isEmpty()) {
            displayBuilder.putString("Name", customName);
            displayBuilder.putList("Lore", NbtType.STRING, List.of("§r§8[" + label + "]"));
        } else {
            displayBuilder.putString("Name", "§r§7" + label);
        }
        NbtMap tag = NbtMap.builder().putCompound("display", displayBuilder.build()).build();
        return ItemData.builder()
                .definition(paper)
                .damage(0)
                .count(Math.max(1, item.getCount()))
                .tag(tag)
                .blockDefinition(null)
                .usingNetId(true)
                .netId(item.getNetId())
                .build();
    }

    ItemDescriptorWithCount remapIngredientForWrite(ItemDescriptorWithCount ingredient) {
        ItemDescriptorWithCount mapped = remapIngredient(ingredient);
        return mapped != null ? mapped : ItemDescriptorWithCount.EMPTY;
    }

    ItemDescriptorWithCount remapIngredientToServer(ItemDescriptorWithCount ingredient) {
        if (ingredient == null || !(ingredient.getDescriptor() instanceof DefaultDescriptor descriptor)) return ingredient;
        ItemDefinition source = descriptor.getItemId();
        if (source == null || source.getRuntimeId() == 0 || source.getIdentifier() == null) return ingredient;
        boolean split = table.renames().splitToServer(source.getIdentifier(), descriptor.getAuxValue()) != null;
        ItemDefinition target = table.serverItem(table.serverName(source.getIdentifier(), descriptor.getAuxValue()));
        if (target == null) return ingredient;
        return new ItemDescriptorWithCount(
                new DefaultDescriptor(target, split ? 0 : descriptor.getAuxValue(), descriptor.getIdentifier()),
                ingredient.getCount());
    }

    ItemDescriptorWithCount remapIngredient(ItemDescriptorWithCount ingredient) {
        if (ingredient == null || !(ingredient.getDescriptor() instanceof DefaultDescriptor descriptor)) {
            return ingredient;
        }
        ItemDefinition source = descriptor.getItemId();
        if (source == null || source.getRuntimeId() == 0 || source.getIdentifier() == null) return ingredient;
        // The encoder remaps recipes a second time. A legacy name such as minecraft:scute is unknown to
        // the server, so looking it up again would empty the ingredient and hang the recipe book.
        if (table.isTranslated(source)) return ingredient;
        ItemDefinition target = table.clientItem(source.getIdentifier());
        if (target == null) return null;
        ItemRenames.Alias alias = table.renames().toClient(source.getIdentifier());
        int aux = alias == null ? descriptor.getAuxValue() : alias.applyTo(descriptor.getAuxValue());
        return new ItemDescriptorWithCount(
                new DefaultDescriptor(target, aux, descriptor.getIdentifier()),
                ingredient.getCount());
    }

    private static ItemData withBlock(ItemData item, UnaryOperator<Integer> map) {
        return item.toBuilder().blockDefinition(definition(map.apply(item.getBlockDefinition().getRuntimeId()))).build();
    }

    static BlockDefinition definition(int id) {
        return new SimpleBlockDefinition("unknown", id, NbtMap.EMPTY);
    }
}
