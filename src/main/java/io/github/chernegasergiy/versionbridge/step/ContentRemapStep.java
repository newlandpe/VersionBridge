package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.github.chernegasergiy.versionbridge.content.KnownContent;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleBlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.CreativeItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryActionData;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.cloudburstmc.nbt.NbtMap;

/** Предмети, сутності та блоки в них, яких не знає старий клієнт. */
public final class ContentRemapStep implements ProtocolStep {
    private static final String FALLING_BLOCK = "minecraft:falling_block";

    private final java.util.Set<Long> fallingBlocks = new java.util.HashSet<>();
    private BlockMapping mapping;
    private KnownContent items;
    private KnownContent entities;

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof StartGamePacket start) {
            fallingBlocks.clear();
            mapping = start.isBlockNetworkIdsHashed() ? BlockMapping.forProtocol(context.clientProtocol()) : null;
            items = KnownContent.load("items", context.clientProtocol());
            entities = KnownContent.load("entities", context.clientProtocol());
            if (items == null || entities == null) {
                context.warnOnce("Немає списків предметів/сутностей: запустіть tools/gen_content.py і перезберіть");
            }
        } else if (packet instanceof InventoryContentPacket content) {
            content.getContents().replaceAll(this::toClient);
        } else if (packet instanceof InventorySlotPacket slot) {
            slot.setItem(toClient(slot.getItem()));
        } else if (packet instanceof MobEquipmentPacket equipment) {
            equipment.setItem(toClient(equipment.getItem()));
        } else if (packet instanceof MobArmorEquipmentPacket armor) {
            armor.setHelmet(toClient(armor.getHelmet()));
            armor.setChestplate(toClient(armor.getChestplate()));
            armor.setLeggings(toClient(armor.getLeggings()));
            armor.setBoots(toClient(armor.getBoots()));
        } else if (packet instanceof CreativeContentPacket creative) {
            creative.getContents().removeIf(c -> toClient(c.getItem()) == ItemData.AIR);
            creative.getContents().replaceAll(c ->
                    new CreativeItemData(toClient(c.getItem()), c.getNetId(), c.getGroupId()));
        } else if (packet instanceof CraftingDataPacket crafting) {
            // Рецепти поки не перекладаються: краще без них, ніж краш.
            crafting.getCraftingData().clear();
            crafting.getPotionMixData().clear();
            crafting.getContainerMixData().clear();
            crafting.getMaterialReducers().clear();
            crafting.setCleanRecipes(true);
        } else if (packet instanceof AddItemEntityPacket dropped) {
            ItemData item = toClient(dropped.getItemInHand());
            if (item == ItemData.AIR) return;
            dropped.setItemInHand(item);
        } else if (packet instanceof AddPlayerPacket player) {
            player.setHand(toClient(player.getHand()));
        } else if (packet instanceof AddEntityPacket entity) {
            if (entities != null && !entities.contains(entity.getIdentifier())) return;
            if (FALLING_BLOCK.equals(entity.getIdentifier())) {
                fallingBlocks.add(entity.getRuntimeEntityId());
            }
            remapMetadata(entity.getMetadata(), entity.getRuntimeEntityId());
        } else if (packet instanceof SetEntityDataPacket data) {
            remapMetadata(data.getMetadata(), data.getRuntimeEntityId());
        }
        out.accept(packet);
    }

    @Override
    public void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof InventoryTransactionPacket transaction) {
            if (transaction.getItemInHand() != null) {
                transaction.setItemInHand(toServer(transaction.getItemInHand()));
            }
            remapActions(transaction.getActions());
        } else if (packet instanceof PlayerAuthInputPacket input) {
            ItemUseTransaction use = input.getItemUseTransaction();
            if (use != null) {
                if (use.getItemInHand() != null) use.setItemInHand(toServer(use.getItemInHand()));
                remapActions(use.getActions());
            }
        } else if (packet instanceof MobEquipmentPacket equipment) {
            equipment.setItem(toServer(equipment.getItem()));
        }
        out.accept(packet);
    }

    private void remapActions(List<InventoryActionData> actions) {
        actions.replaceAll(a -> new InventoryActionData(a.getSource(), a.getSlot(),
                toServer(a.getFromItem()), toServer(a.getToItem()), a.getStackNetworkId()));
    }

    private void remapMetadata(EntityDataMap metadata, long entity) {
        if (mapping == null) return;
        for (var entry : metadata.entrySet()) {
            if (entry.getValue() instanceof BlockDefinition block) {
                entry.setValue(definition(mapping.toClient(block.getRuntimeId())));
            }
        }
        Integer variant = fallingBlocks.contains(entity) ? metadata.get(EntityDataTypes.VARIANT) : null;
        if (variant != null) {
            metadata.put(EntityDataTypes.VARIANT, mapping.toClient(variant));
        }
    }

    private ItemData toClient(ItemData item) {
        if (item == null || item.getDefinition() == null || item.getDefinition().getRuntimeId() == 0) {
            return item;
        }
        if (items != null && !item.getDefinition().isComponentBased()
                && !items.contains(item.getDefinition().getIdentifier())) {
            return ItemData.AIR;
        }
        BlockDefinition block = item.getBlockDefinition();
        // 0 означає "предмет не є блоком".
        if (mapping == null || block == null || block.getRuntimeId() == 0) return item;
        if (!mapping.knows(block.getRuntimeId())) return ItemData.AIR;
        return withBlock(item, mapping::toClient);
    }

    private ItemData toServer(ItemData item) {
        if (mapping == null || item == null || item.getBlockDefinition() == null
                || item.getBlockDefinition().getRuntimeId() == 0) {
            return item;
        }
        return withBlock(item, mapping::toServer);
    }

    private static ItemData withBlock(ItemData item, UnaryOperator<Integer> map) {
        return item.toBuilder().blockDefinition(definition(map.apply(item.getBlockDefinition().getRuntimeId()))).build();
    }

    private static BlockDefinition definition(int id) {
        return new SimpleBlockDefinition("unknown", id, NbtMap.EMPTY);
    }
}
