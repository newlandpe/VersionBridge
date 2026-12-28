package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.ProtocolVersions;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.github.chernegasergiy.versionbridge.content.ItemRenames;
import io.github.chernegasergiy.versionbridge.content.KnownContent;
import io.github.chernegasergiy.versionbridge.content.LegacySignNbt;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.data.ParticleType;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityEventType;
import org.cloudburstmc.protocol.bedrock.data.inventory.CreativeItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.CreativeItemGroup;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** Items, entities, recipes, and their blocks that an older client does not know. */
public final class ContentRemapStep implements ProtocolStep {
    private final ItemTable itemTable = new ItemTable();
    private final ItemTranslator items = new ItemTranslator(itemTable);
    private final RecipeRemapper recipes = new RecipeRemapper(itemTable, items);
    private final TradeRemapper trades = new TradeRemapper(itemTable);
    private final EntityRemapper entities = new EntityRemapper();
    private final BiomeFilter biomes = new BiomeFilter();

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (translateClientbound(packet, context)) {
            out.accept(packet);
        }
    }

    /** @return false if the client must not receive the packet */
    private boolean translateClientbound(BedrockPacket packet, TranslationContext context) {
        if (packet instanceof StartGamePacket start) {
            startGame(start, context);
        } else if (packet instanceof ItemComponentPacket components) {
            replaceItemComponents(components, context);
        } else if (packet instanceof AvailableEntityIdentifiersPacket identifiers) {
            entities.filterEntityIdentifiers(identifiers);
        } else if (packet instanceof BiomeDefinitionListPacket definitions) {
            biomes.filterBiomeDefinitions(definitions);
        } else if (packet instanceof CreativeContentPacket creative) {
            filterCreativeContent(creative);
        } else if (packet instanceof CraftingDataPacket crafting) {
            recipes.remapCraftingData(crafting, context.clientProtocol());
        } else if (packet instanceof UpdateTradePacket trade) {
            trades.filterTradeOffers(trade);
        } else if (packet instanceof BlockEntityDataPacket blockEntity) {
            if (context.clientProtocol() < ProtocolVersions.V1_20_0) {
                convertLegacySign(blockEntity);
            }
        } else if (packet instanceof AddItemEntityPacket dropped) {
            return translateDroppedItem(dropped);
        } else if (packet instanceof AddPlayerPacket player) {
            entities.remapMetadata(player.getMetadata(), player.getRuntimeEntityId(), context);
        } else if (packet instanceof AddEntityPacket entity) {
            return entities.add(entity, context);
        } else if (packet instanceof RemoveEntityPacket remove) {
            return entities.remove(remove);
        } else if (packet instanceof MoveEntityAbsolutePacket move) {
            return !entities.isHidden(move.getRuntimeEntityId());
        } else if (packet instanceof MoveEntityDeltaPacket move) {
            return !entities.isHidden(move.getRuntimeEntityId());
        } else if (packet instanceof SetEntityMotionPacket motion) {
            return !entities.isHidden(motion.getRuntimeEntityId());
        } else if (packet instanceof EntityEventPacket event) {
            if (entities.isHidden(event.getRuntimeEntityId())) {
                return false;
            }
            if (event.getType() == EntityEventType.EATING_ITEM) {
                Integer data = translatePackedItem(event.getData());
                if (data == null) {
                    return false;
                }
                event.setData(data);
            }
        } else if (packet instanceof LevelEventPacket event && event.getType() == ParticleType.ICON_CRACK) {
            Integer data = translatePackedItem(event.getData());
            if (data == null) {
                return false;
            }
            event.setData(data);
        } else if (packet instanceof PlayerListPacket list) {
            SkinNormalizer.normalizePlayerListSkins(list);
        } else if (packet instanceof PlayerSkinPacket skin) {
            SkinNormalizer.normalizePlayerSkin(skin);
        } else if (packet instanceof SetEntityDataPacket data) {
            if (entities.isHidden(data.getRuntimeEntityId())) {
                return false;
            }
            entities.remapMetadata(data.getMetadata(), data.getRuntimeEntityId(), context);
        }
        return true;
    }

    @Override
    public void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof EntityEventPacket event && event.getType() == EntityEventType.EATING_ITEM) {
            translateEatenItemToServer(event);
        }
        out.accept(packet);
    }

    /** Returns the same instance if the item was not renamed. */
    public static NbtMap toLegacyTradeItem(NbtMap item, ItemRenames renames) {
        return TradeRemapper.toLegacyTradeItem(item, renames);
    }

    private void startGame(StartGamePacket start, TranslationContext context) {
        int protocol = context.clientProtocol();
        BlockMapping mapping = start.isBlockNetworkIdsHashed() ? BlockMapping.forProtocol(protocol) : null;
        KnownContent knownBlocks = KnownContent.load("blocks", protocol);
        itemTable.reset(protocol);
        items.reset(mapping, knownBlocks);
        entities.reset(mapping, protocol);
        biomes.reset(protocol);
        if (knownBlocks != null && start.getBlockProperties() != null) {
            start.getBlockProperties().removeIf(property -> !knownBlocks.contains(property.getName()));
        }
        context.itemRemappers(
                items::toClient,
                items::toServer,
                items::remapIngredientForWrite,
                items::remapIngredientToServer
        );
        if (start.getItemDefinitions() != null && !start.getItemDefinitions().isEmpty()) {
            start.setItemDefinitions(itemTable.install(start.getItemDefinitions(), context));
        }
        if (!itemTable.hasItemList() || !entities.hasEntityList()) {
            context.warnOnce("Missing item/entity lists: run tools/gen_content.py and rebuild");
        }
    }

    private void replaceItemComponents(ItemComponentPacket components, TranslationContext context) {
        if (components.getItems().isEmpty()) {
            return;
        }
        List<ItemDefinition> target = itemTable.install(components.getItems(), context);
        components.getItems().clear();
        components.getItems().addAll(target);
    }

    private void filterCreativeContent(CreativeContentPacket creative) {
        // Preserve group indexes so CreativeItemData.groupId remains correct.
        creative.getGroups().replaceAll(g -> new CreativeItemGroup(
                g.getCategory(), g.getName(), g.getIcon() == null ? ItemData.AIR : items.toClient(g.getIcon())));
        List<CreativeItemData> kept = new ArrayList<>(creative.getContents().size());
        for (CreativeItemData entry : creative.getContents()) {
            ItemData mapped = items.toClient(entry.getItem());
            if (mapped != ItemData.AIR) {
                kept.add(new CreativeItemData(mapped, entry.getNetId(), entry.getGroupId()));
            }
        }
        creative.getContents().clear();
        creative.getContents().addAll(kept);
    }

    private boolean translateDroppedItem(AddItemEntityPacket dropped) {
        ItemData item = items.toClient(dropped.getItemInHand());
        if (item == ItemData.AIR) {
            return false;
        }
        dropped.setItemInHand(item);
        return true;
    }

    /**
     * Translates event data holding an item runtime ID in the high 16 bits and its meta in the low 16.
     *
     * @return null if the client does not know the item
     */
    private Integer translatePackedItem(int data) {
        int itemId = data >> 16;
        int meta = itemTable.clientMeta(itemId, data & 0xFFFF);
        Integer mapped = itemTable.remapItemIdToClient(itemId);
        return mapped == null ? null : (mapped << 16) | meta;
    }

    private void translateEatenItemToServer(EntityEventPacket event) {
        int meta = event.getData() & 0xFFFF;
        ItemDefinition clientDef = itemTable.clientItem(event.getData() >> 16);
        if (clientDef == null) {
            return;
        }
        String name = clientDef.getIdentifier();
        boolean split = itemTable.renames().splitToServer(name, meta) != null;
        ItemDefinition serverDef = itemTable.serverItem(itemTable.serverName(name, meta));
        if (serverDef != null) {
            event.setData((serverDef.getRuntimeId() << 16) | (split ? 0 : meta));
        }
    }

    private static void convertLegacySign(BlockEntityDataPacket packet) {
        NbtMap data = packet.getData();
        NbtMap converted = LegacySignNbt.convert(data);
        if (converted != data) {
            packet.setData(converted);
        }
    }
}
