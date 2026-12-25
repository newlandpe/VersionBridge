package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.github.chernegasergiy.versionbridge.content.KnownContent;
import io.github.chernegasergiy.versionbridge.content.KnownItems;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleBlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes;
import org.cloudburstmc.protocol.bedrock.data.inventory.CreativeItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.CreativeItemGroup;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.RecipeUnlockingRequirement;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.FurnaceRecipeData;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.RecipeData;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.ShapedRecipeData;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.ShapelessRecipeData;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.SmithingTransformRecipeData;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.SmithingTrimRecipeData;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ComplexAliasDescriptor;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.DefaultDescriptor;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.DeferredDescriptor;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.InvalidDescriptor;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ItemDescriptor;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ItemDescriptorWithCount;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ItemTagDescriptor;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.MolangDescriptor;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryActionData;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** Items, entities, recipes, and their blocks that an older client does not know. */
public final class ContentRemapStep implements ProtocolStep {
    private static final String FALLING_BLOCK = "minecraft:falling_block";
    private static final RecipeUnlockingRequirement ALWAYS_UNLOCKED =
            new RecipeUnlockingRequirement(RecipeUnlockingRequirement.UnlockingContext.ALWAYS_UNLOCKED);

    private final java.util.Set<Long> fallingBlocks = new java.util.HashSet<>();
    private BlockMapping mapping;
    private KnownContent items;
    private KnownContent entities;
    private KnownItems itemPalette;
    private final java.util.Map<String, ItemDefinition> serverItems = new java.util.HashMap<>();
    private final java.util.Map<String, ItemDefinition> clientItems = new java.util.HashMap<>();

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof StartGamePacket start) {
            fallingBlocks.clear();
            mapping = start.isBlockNetworkIdsHashed() ? BlockMapping.forProtocol(context.clientProtocol()) : null;
            items = KnownContent.load("items", context.clientProtocol());
            entities = KnownContent.load("entities", context.clientProtocol());
            itemPalette = KnownItems.load(context.clientProtocol());
            serverItems.clear();
            clientItems.clear();
            if (start.getItemDefinitions() != null && !start.getItemDefinitions().isEmpty()) {
                installServerItems(start.getItemDefinitions(), context);
                List<ItemDefinition> target = mapItemDefinitions(start.getItemDefinitions());
                start.setItemDefinitions(target);
                installClientItems(target, context);
            }
            if (items == null || entities == null) {
                context.warnOnce("Немає списків предметів/сутностей: запустіть tools/gen_content.py і перезберіть");
            }
        } else if (packet instanceof ItemComponentPacket components) {
            if (!components.getItems().isEmpty()) {
                installServerItems(components.getItems(), context);
                List<ItemDefinition> target = mapItemDefinitions(components.getItems());
                components.getItems().clear();
                components.getItems().addAll(target);
                installClientItems(target, context);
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
            // Preserve group indexes so CreativeItemData.groupId remains correct.
            creative.getGroups().replaceAll(g -> new CreativeItemGroup(
                    g.getCategory(), g.getName(), g.getIcon() == null ? ItemData.AIR : toClient(g.getIcon())));
            creative.getContents().removeIf(c -> toClient(c.getItem()) == ItemData.AIR);
            creative.getContents().replaceAll(c ->
                    new CreativeItemData(toClient(c.getItem()), c.getNetId(), c.getGroupId()));
        } else if (packet instanceof CraftingDataPacket crafting) {
            remapCraftingData(crafting, context.clientProtocol());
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
            remapMetadata(entity.getMetadata(), entity.getRuntimeEntityId(), context.clientProtocol());
        } else if (packet instanceof SetEntityDataPacket data) {
            remapMetadata(data.getMetadata(), data.getRuntimeEntityId(), context.clientProtocol());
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

    private void remapCraftingData(CraftingDataPacket crafting, int clientProtocol) {
        filterRecipes(crafting.getCraftingData(), clientProtocol);
        filterTypedRecipes(crafting.getShapedData(), clientProtocol);
        filterTypedRecipes(crafting.getShapelessData(), clientProtocol);
        filterTypedRecipes(crafting.getShapelessUserData(), clientProtocol);
        filterTypedRecipes(crafting.getShapelessChemistryData(), clientProtocol);
        filterTypedRecipes(crafting.getShapedChemistryData(), clientProtocol);
        filterTypedRecipes(crafting.getSmithingTransformData(), clientProtocol);
        filterTypedRecipes(crafting.getSmithingTrimData(), clientProtocol);
    }

    private void filterRecipes(List<RecipeData> list, int clientProtocol) {
        if (list.isEmpty()) return;
        List<RecipeData> kept = new ArrayList<>(list.size());
        for (RecipeData recipe : list) {
            RecipeData mapped = remapRecipe(recipe, clientProtocol);
            if (mapped != null) kept.add(mapped);
        }
        list.clear();
        list.addAll(kept);
    }

    @SuppressWarnings("unchecked")
    private <R extends RecipeData> void filterTypedRecipes(List<R> list, int clientProtocol) {
        if (list.isEmpty()) return;
        List<R> kept = new ArrayList<>(list.size());
        for (R recipe : list) {
            RecipeData mapped = remapRecipe(recipe, clientProtocol);
            if (mapped != null) kept.add((R) mapped);
        }
        list.clear();
        list.addAll(kept);
    }

    private RecipeData remapRecipe(RecipeData recipe, int clientProtocol) {
        if (recipe instanceof ShapedRecipeData shaped) {
            if (!supportsIngredients(shaped.getIngredients(), clientProtocol)) return null;
            List<ItemData> results = remapResults(shaped.getResults());
            if (results == null) return null;
            RecipeUnlockingRequirement req = sanitizeRequirement(shaped.getRequirement(), clientProtocol);
            return ShapedRecipeData.of(shaped.getType(), shaped.getId(), shaped.getWidth(), shaped.getHeight(),
                    shaped.getIngredients(), results, shaped.getUuid(), shaped.getTag(),
                    shaped.getPriority(), shaped.getNetId(), shaped.isAssumeSymmetry(), req);
        }
        if (recipe instanceof ShapelessRecipeData shapeless) {
            if (!supportsIngredients(shapeless.getIngredients(), clientProtocol)) return null;
            List<ItemData> results = remapResults(shapeless.getResults());
            if (results == null) return null;
            RecipeUnlockingRequirement req = sanitizeRequirement(shapeless.getRequirement(), clientProtocol);
            return ShapelessRecipeData.of(shapeless.getType(), shapeless.getId(),
                    shapeless.getIngredients(), results, shapeless.getUuid(), shapeless.getTag(),
                    shapeless.getPriority(), shapeless.getNetId(), req);
        }
        if (recipe instanceof SmithingTransformRecipeData transform) {
            if (clientProtocol < 567) return null;
            if (!supportsDescriptor(transform.getTemplate(), clientProtocol)
                    || !supportsDescriptor(transform.getBase(), clientProtocol)
                    || !supportsDescriptor(transform.getAddition(), clientProtocol)) {
                return null;
            }
            ItemData result = remapRecipeItem(transform.getResult());
            if (result == null) return null;
            return SmithingTransformRecipeData.of(transform.getId(), transform.getTemplate(),
                    transform.getBase(), transform.getAddition(), result, transform.getTag(), transform.getNetId());
        }
        if (recipe instanceof SmithingTrimRecipeData trim) {
            if (clientProtocol < 582) return null;
            if (!supportsDescriptor(trim.getTemplate(), clientProtocol)
                    || !supportsDescriptor(trim.getBase(), clientProtocol)
                    || !supportsDescriptor(trim.getAddition(), clientProtocol)) {
                return null;
            }
            return trim;
        }
        if (recipe instanceof FurnaceRecipeData furnace) {
            ItemData result = remapRecipeItem(furnace.getResult());
            if (result == null) return null;
            return furnace.hasData()
                    ? FurnaceRecipeData.of(furnace.getInputId(), furnace.getInputData(), result, furnace.getTag())
                    : FurnaceRecipeData.of(furnace.getInputId(), result, furnace.getTag());
        }
        return recipe;
    }

    private List<ItemData> remapResults(List<ItemData> results) {
        List<ItemData> mapped = new ArrayList<>(results.size());
        for (ItemData item : results) {
            ItemData next = remapRecipeItem(item);
            if (next == null) return null;
            mapped.add(next);
        }
        return mapped;
    }

    /** @return null if the client does not know the item or its block (the recipe must be dropped). */
    private ItemData remapRecipeItem(ItemData item) {
        if (item == null || item.getDefinition() == null || item.getDefinition().getRuntimeId() == 0) {
            return item;
        }
        ItemData remapped = toClient(item);
        return remapped == ItemData.AIR ? null : remapped;
    }

    private boolean supportsIngredients(List<ItemDescriptorWithCount> ingredients, int clientProtocol) {
        for (ItemDescriptorWithCount entry : ingredients) {
            if (!supportsDescriptor(entry, clientProtocol)) return false;
        }
        return true;
    }

    private boolean supportsDescriptor(ItemDescriptorWithCount entry, int clientProtocol) {
        if (entry == null) return true;
        ItemDescriptor desc = entry.getDescriptor();
        if (desc == null || desc instanceof InvalidDescriptor) return true;
        if (desc instanceof DefaultDescriptor defDesc) {
            ItemDefinition def = defDesc.getItemId();
            if (def == null || def.getRuntimeId() == 0 || def.isComponentBased()) return true;
            String id = def.getIdentifier();
            return items == null || id == null || "unknown".equals(id) || items.contains(id);
        }
        if (desc instanceof ItemTagDescriptor || desc instanceof MolangDescriptor || desc instanceof DeferredDescriptor) {
            return clientProtocol >= 554;
        }
        if (desc instanceof ComplexAliasDescriptor) {
            return clientProtocol >= 575;
        }
        return false;
    }

    private RecipeUnlockingRequirement sanitizeRequirement(RecipeUnlockingRequirement req, int clientProtocol) {
        if (req == null) return RecipeUnlockingRequirement.INVALID;
        if (!req.isInvalid() && !supportsIngredients(req.getIngredients(), clientProtocol)) {
            return ALWAYS_UNLOCKED;
        }
        return req;
    }

    private void remapActions(List<InventoryActionData> actions) {
        actions.replaceAll(a -> new InventoryActionData(a.getSource(), a.getSlot(),
                toServer(a.getFromItem()), toServer(a.getToItem()), a.getStackNetworkId()));
    }

    private void remapMetadata(EntityDataMap metadata, long entity, int clientProtocol) {
        // Added after 1.21.50; older codec helpers throw while encoding this metadata key.
        if (clientProtocol < 766) {
            metadata.remove(EntityDataTypes.VISIBLE_MOB_EFFECTS);
        }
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
        String identifier = item.getDefinition().getIdentifier();
        if (items != null && !item.getDefinition().isComponentBased()
                && !items.contains(identifier)) {
            return ItemData.AIR;
        }
        ItemDefinition targetDefinition = clientItems.get(identifier);
        if (targetDefinition != null && targetDefinition.getRuntimeId() != item.getDefinition().getRuntimeId()) {
            item = item.toBuilder().definition(targetDefinition).build();
        }
        BlockDefinition block = item.getBlockDefinition();
        // 0 means "the item is not a block".
        if (mapping == null || block == null || block.getRuntimeId() == 0) return item;
        if (!mapping.knows(block.getRuntimeId())) return ItemData.AIR;
        return withBlock(item, mapping::toClient);
    }

    private ItemData toServer(ItemData item) {
        if (item == null || item.getDefinition() == null) return item;
        ItemDefinition serverDefinition = serverItems.get(item.getDefinition().getIdentifier());
        if (serverDefinition == null && items != null && !item.getDefinition().isComponentBased()
                && !items.contains(item.getDefinition().getIdentifier())) return ItemData.AIR;
        if (serverDefinition != null && serverDefinition.getRuntimeId() != item.getDefinition().getRuntimeId()) {
            item = item.toBuilder().definition(serverDefinition).build();
        }
        if (mapping == null || item.getBlockDefinition() == null || item.getBlockDefinition().getRuntimeId() == 0) return item;
        return withBlock(item, mapping::toServer);
    }

    private void installServerItems(List<ItemDefinition> definitions, TranslationContext context) {
        serverItems.clear();
        for (ItemDefinition definition : definitions) {
            if (definition.getIdentifier() != null) serverItems.put(definition.getIdentifier(), definition);
        }
        context.serverItemDefinitions(definitions);
    }

    private List<ItemDefinition> mapItemDefinitions(List<ItemDefinition> definitions) {
        List<ItemDefinition> target = new ArrayList<>(definitions.size());
        for (ItemDefinition definition : definitions) {
            String identifier = definition.getIdentifier();
            if (identifier == null || (items != null && !definition.isComponentBased() && !items.contains(identifier))) {
                continue;
            }
            Integer runtimeId = itemPalette == null ? null : itemPalette.runtimeId(identifier);
            if (itemPalette != null && runtimeId == null && !definition.isComponentBased()) continue;
            int id = runtimeId == null ? definition.getRuntimeId() : runtimeId;
            ItemDefinition mapped = new SimpleItemDefinition(identifier, id, definition.getVersion(),
                    definition.isComponentBased(), definition.getComponentData());
            clientItems.put(identifier, mapped);
            target.add(mapped);
        }
        return target;
    }

    private void installClientItems(List<ItemDefinition> definitions, TranslationContext context) {
        context.clientItemDefinitions(definitions);
    }

    private static ItemData withBlock(ItemData item, UnaryOperator<Integer> map) {
        return item.toBuilder().blockDefinition(definition(map.apply(item.getBlockDefinition().getRuntimeId()))).build();
    }

    private static BlockDefinition definition(int id) {
        return new SimpleBlockDefinition("unknown", id, NbtMap.EMPTY);
    }
}
