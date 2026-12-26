package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.github.chernegasergiy.versionbridge.content.ItemRenames;
import io.github.chernegasergiy.versionbridge.content.KnownContent;
import io.github.chernegasergiy.versionbridge.content.KnownItems;
import io.github.chernegasergiy.versionbridge.content.KnownEntityRuntimeIds;
import io.github.chernegasergiy.versionbridge.content.LegacySignNbt;
import io.github.chernegasergiy.versionbridge.core.TranslatedBlockDefinition;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtMapBuilder;
import org.cloudburstmc.nbt.NbtType;
import org.cloudburstmc.protocol.bedrock.data.ParticleType;
import org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitions;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleBlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityEventType;
import org.cloudburstmc.protocol.bedrock.data.inventory.CreativeItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.CreativeItemGroup;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.skin.SerializedSkin;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.ContainerMixData;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.MaterialReducer;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.PotionMixData;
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
    private final java.util.Set<Long> hiddenEntities = new java.util.HashSet<>();
    private final java.util.Map<Long, Long> uniqueToRuntime = new java.util.HashMap<>();
    private BlockMapping mapping;
    private KnownContent items;
    private KnownContent blocks;
    private ItemRenames renames = ItemRenames.NONE;
    private KnownContent entities;
    private KnownContent biomes;
    private KnownItems itemPalette;
    private KnownEntityRuntimeIds entityRuntimeIds;
    private final java.util.Map<String, ItemDefinition> serverItems = new java.util.HashMap<>();
    private final java.util.Map<Integer, ItemDefinition> serverItemsById = new java.util.HashMap<>();
    private final java.util.Map<String, ItemDefinition> clientItems = new java.util.HashMap<>();
    private final java.util.Map<Integer, ItemDefinition> clientItemsById = new java.util.HashMap<>();
    // Definitions this step created itself, compared by identity: anything carrying one is already translated.
    private final java.util.Set<ItemDefinition> translated =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof StartGamePacket start) {
            fallingBlocks.clear();
            hiddenEntities.clear();
            uniqueToRuntime.clear();
            mapping = start.isBlockNetworkIdsHashed() ? BlockMapping.forProtocol(context.clientProtocol()) : null;
            items = KnownContent.load("items", context.clientProtocol());
            renames = ItemRenames.load(context.clientProtocol());
            entities = KnownContent.load("entities", context.clientProtocol());
            biomes = KnownContent.load("biomes", context.clientProtocol());
            KnownContent knownBlocks = KnownContent.load("blocks", context.clientProtocol());
            blocks = knownBlocks;
            itemPalette = KnownItems.load(context.clientProtocol());
            entityRuntimeIds = KnownEntityRuntimeIds.load(context.clientProtocol());
            if (knownBlocks != null && start.getBlockProperties() != null) {
                start.getBlockProperties().removeIf(property -> !knownBlocks.contains(property.getName()));
            }
            context.itemRemappers(
                    this::toClient,
                    this::toServer,
                    this::remapIngredientForWrite,
                    this::remapIngredientToServer
            );
            serverItems.clear();
            serverItemsById.clear();
            clientItems.clear();
            clientItemsById.clear();
            translated.clear();
            if (start.getItemDefinitions() != null && !start.getItemDefinitions().isEmpty()) {
                installServerItems(start.getItemDefinitions(), context);
                List<ItemDefinition> target = mapItemDefinitions(start.getItemDefinitions());
                start.setItemDefinitions(target);
                installClientItems(target, context);
            }
            if (items == null || entities == null) {
                context.warnOnce("Missing item/entity lists: run tools/gen_content.py and rebuild");
            }
        } else if (packet instanceof ItemComponentPacket components) {
            if (!components.getItems().isEmpty()) {
                installServerItems(components.getItems(), context);
                List<ItemDefinition> target = mapItemDefinitions(components.getItems());
                components.getItems().clear();
                components.getItems().addAll(target);
                installClientItems(target, context);
            }
        } else if (packet instanceof AvailableEntityIdentifiersPacket identifiers) {
            filterEntityIdentifiers(identifiers);
        } else if (packet instanceof BiomeDefinitionListPacket definitions) {
            filterBiomeDefinitions(definitions);
        } else if (packet instanceof CreativeContentPacket creative) {
            // Preserve group indexes so CreativeItemData.groupId remains correct.
            creative.getGroups().replaceAll(g -> new CreativeItemGroup(
                    g.getCategory(), g.getName(), g.getIcon() == null ? ItemData.AIR : toClient(g.getIcon())));
            List<CreativeItemData> kept = new ArrayList<>(creative.getContents().size());
            for (CreativeItemData entry : creative.getContents()) {
                ItemData mapped = toClient(entry.getItem());
                if (mapped != ItemData.AIR) {
                    kept.add(new CreativeItemData(mapped, entry.getNetId(), entry.getGroupId()));
                }
            }
            creative.getContents().clear();
            creative.getContents().addAll(kept);
        } else if (packet instanceof CraftingDataPacket crafting) {
            remapCraftingData(crafting, context.clientProtocol());
        } else if (packet instanceof UpdateTradePacket trade) {
            filterTradeOffers(trade);
        } else if (packet instanceof BlockEntityDataPacket blockEntity) {
            if (context.clientProtocol() < 589) {
                convertLegacySign(blockEntity);
            }
        } else if (packet instanceof AddItemEntityPacket dropped) {
            ItemData item = toClient(dropped.getItemInHand());
            if (item == ItemData.AIR) return;
            dropped.setItemInHand(item);
        } else if (packet instanceof AddPlayerPacket player) {
            remapMetadata(player.getMetadata(), player.getRuntimeEntityId(), context);
        } else if (packet instanceof AddEntityPacket entity) {
            uniqueToRuntime.put(entity.getUniqueEntityId(), entity.getRuntimeEntityId());
            if (entities != null && !entities.contains(entity.getIdentifier())) {
                hiddenEntities.add(entity.getRuntimeEntityId());
                return;
            }
            if (FALLING_BLOCK.equals(entity.getIdentifier())) {
                fallingBlocks.add(entity.getRuntimeEntityId());
            }
            remapMetadata(entity.getMetadata(), entity.getRuntimeEntityId(), context);
        } else if (packet instanceof RemoveEntityPacket remove) {
            Long runtimeId = uniqueToRuntime.remove(remove.getUniqueEntityId());
            if (runtimeId != null) {
                fallingBlocks.remove(runtimeId);
                if (hiddenEntities.remove(runtimeId)) return;
            }
        } else if (packet instanceof MoveEntityAbsolutePacket move) {
            if (hiddenEntities.contains(move.getRuntimeEntityId())) return;
        } else if (packet instanceof MoveEntityDeltaPacket move) {
            if (hiddenEntities.contains(move.getRuntimeEntityId())) return;
        } else if (packet instanceof SetEntityMotionPacket motion) {
            if (hiddenEntities.contains(motion.getRuntimeEntityId())) return;
        } else if (packet instanceof EntityEventPacket event) {
            if (hiddenEntities.contains(event.getRuntimeEntityId())) return;
            if (event.getType() == EntityEventType.EATING_ITEM) {
                int itemId = event.getData() >> 16;
                int meta = clientMeta(itemId, event.getData() & 0xFFFF);
                Integer mapped = remapItemIdToClient(itemId);
                if (mapped == null) return;
                event.setData((mapped << 16) | meta);
            }
        } else if (packet instanceof LevelEventPacket event && event.getType() == ParticleType.ICON_CRACK) {
            int itemId = event.getData() >> 16;
            int meta = clientMeta(itemId, event.getData() & 0xFFFF);
            Integer mapped = remapItemIdToClient(itemId);
            if (mapped == null) return;
            event.setData((mapped << 16) | meta);
        } else if (packet instanceof PlayerListPacket list) {
            normalizePlayerListSkins(list);
        } else if (packet instanceof PlayerSkinPacket skinPacket) {
            normalizePlayerSkin(skinPacket);
        } else if (packet instanceof SetEntityDataPacket data) {
            if (hiddenEntities.contains(data.getRuntimeEntityId())) return;
            remapMetadata(data.getMetadata(), data.getRuntimeEntityId(), context);
        }
        out.accept(packet);
    }

    @Override
    public void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof EntityEventPacket event && event.getType() == EntityEventType.EATING_ITEM) {
            int itemId = event.getData() >> 16;
            int meta = event.getData() & 0xFFFF;
            ItemDefinition clientDef = clientItemsById.get(itemId);
            if (clientDef != null) {
                String name = clientDef.getIdentifier();
                boolean split = renames.splitToServer(name, meta) != null;
                ItemDefinition serverDef = serverItems.get(serverName(name, meta));
                if (serverDef != null) {
                    event.setData((serverDef.getRuntimeId() << 16) | (split ? 0 : meta));
                }
            }
        }
        out.accept(packet);
    }

    @SuppressWarnings("deprecation")
    private static void normalizePlayerListSkins(PlayerListPacket list) {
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
    private static void normalizePlayerSkin(PlayerSkinPacket packet) {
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

    private ItemDescriptorWithCount remapIngredientForWrite(ItemDescriptorWithCount ingredient) {
        ItemDescriptorWithCount mapped = remapIngredient(ingredient);
        return mapped != null ? mapped : ItemDescriptorWithCount.EMPTY;
    }

    private ItemDescriptorWithCount remapIngredientToServer(ItemDescriptorWithCount ingredient) {
        if (ingredient == null || !(ingredient.getDescriptor() instanceof DefaultDescriptor descriptor)) return ingredient;
        ItemDefinition source = descriptor.getItemId();
        if (source == null || source.getRuntimeId() == 0 || source.getIdentifier() == null) return ingredient;
        boolean split = renames.splitToServer(source.getIdentifier(), descriptor.getAuxValue()) != null;
        ItemDefinition target = serverItems.get(serverName(source.getIdentifier(), descriptor.getAuxValue()));
        if (target == null) return ingredient;
        return new ItemDescriptorWithCount(
                new DefaultDescriptor(target, split ? 0 : descriptor.getAuxValue(), descriptor.getIdentifier()),
                ingredient.getCount());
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
        remapPotionMixes(crafting.getPotionMixData());
        remapContainerMixes(crafting.getContainerMixData());
        remapMaterialReducers(crafting.getMaterialReducers());
    }

    private void remapPotionMixes(List<PotionMixData> mixes) {
        if (mixes.isEmpty()) return;
        List<PotionMixData> kept = new ArrayList<>(mixes.size());
        for (PotionMixData mix : mixes) {
            Integer input = remapItemIdToClient(mix.getInputId());
            Integer reagent = remapItemIdToClient(mix.getReagentId());
            Integer output = remapItemIdToClient(mix.getOutputId());
            if (input == null || reagent == null || output == null) continue;
            kept.add(new PotionMixData(input, clientMeta(mix.getInputId(), mix.getInputMeta()),
                    reagent, clientMeta(mix.getReagentId(), mix.getReagentMeta()),
                    output, clientMeta(mix.getOutputId(), mix.getOutputMeta())));
        }
        mixes.clear();
        mixes.addAll(kept);
    }

    private void remapContainerMixes(List<ContainerMixData> mixes) {
        if (mixes.isEmpty()) return;
        List<ContainerMixData> kept = new ArrayList<>(mixes.size());
        for (ContainerMixData mix : mixes) {
            Integer input = remapItemIdToClient(mix.getInputId());
            Integer reagent = remapItemIdToClient(mix.getReagentId());
            Integer output = remapItemIdToClient(mix.getOutputId());
            if (input == null || reagent == null || output == null) continue;
            kept.add(new ContainerMixData(input, reagent, output));
        }
        mixes.clear();
        mixes.addAll(kept);
    }

    private void remapMaterialReducers(List<MaterialReducer> reducers) {
        if (reducers.isEmpty()) return;
        List<MaterialReducer> kept = new ArrayList<>(reducers.size());
        for (MaterialReducer reducer : reducers) {
            int rawInput = reducer.getInputId();
            int inputItemId = rawInput >> 16;
            int inputMeta = clientMeta(inputItemId, rawInput & 0x7FFF);
            Integer mappedInput = remapItemIdToClient(inputItemId);
            if (mappedInput == null) continue;
            Object2IntMap<ItemDefinition> counts = new Object2IntOpenHashMap<>();
            boolean valid = true;
            for (Object2IntMap.Entry<ItemDefinition> entry : reducer.getItemCounts().object2IntEntrySet()) {
                ItemDefinition src = entry.getKey();
                if (src == null || src.getIdentifier() == null) {
                    valid = false;
                    break;
                }
                ItemDefinition target = clientItems.get(src.getIdentifier());
                if (target == null) {
                    valid = false;
                    break;
                }
                counts.put(target, entry.getIntValue());
            }
            if (valid) {
                kept.add(new MaterialReducer((mappedInput << 16) | inputMeta, counts));
            }
        }
        reducers.clear();
        reducers.addAll(kept);
    }

    private Integer remapItemIdToClient(int serverRuntimeId) {
        ItemDefinition serverDef = serverItemsById.get(serverRuntimeId);
        if (serverDef == null || serverDef.getIdentifier() == null) return null;
        ItemDefinition clientDef = clientItems.get(serverDef.getIdentifier());
        return clientDef == null ? null : clientDef.getRuntimeId();
    }

    private int clientMeta(int serverRuntimeId, int meta) {
        ItemDefinition serverDef = serverItemsById.get(serverRuntimeId);
        ItemRenames.Alias alias = serverDef == null ? null : renames.toClient(serverDef.getIdentifier());
        return alias == null ? meta : alias.applyTo(meta);
    }

    private String serverName(String clientName, int meta) {
        String split = renames.splitToServer(clientName, meta);
        if (split != null) return split;
        if (serverItems.containsKey(clientName)) return clientName;
        String renamed = renames.renamedToServer(clientName);
        return renamed == null ? clientName : renamed;
    }

    private void filterTradeOffers(UpdateTradePacket trade) {
        if (items == null || trade.getOffers() == null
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
                NbtMap legacy = toLegacyTradeItem(item, renames);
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
        return name.isEmpty() || items.contains(name) || renames.toClient(name) != null;
    }

    /** Returns the same instance if the item was not renamed. */
    public static NbtMap toLegacyTradeItem(NbtMap item, ItemRenames renames) {
        ItemRenames.Alias alias = renames.toClient(item.getString("Name", ""));
        if (alias == null) return item;
        var builder = item.toBuilder();
        builder.put("Name", alias.name());
        builder.putShort("Damage", (short) alias.applyTo(item.getShort("Damage")));
        // The block state carries the new name; the legacy client resolves the block from name and meta.
        builder.remove("Block");
        return builder.build();
    }

    private static void convertLegacySign(BlockEntityDataPacket packet) {
        NbtMap data = packet.getData();
        NbtMap converted = LegacySignNbt.convert(data);
        if (converted != data) {
            packet.setData(converted);
        }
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
            List<ItemDescriptorWithCount> ingredients = remapIngredients(shaped.getIngredients());
            if (ingredients == null) return null;
            List<ItemData> results = remapResults(shaped.getResults());
            if (results == null) return null;
            RecipeUnlockingRequirement req = sanitizeRequirement(shaped.getRequirement(), clientProtocol);
            return ShapedRecipeData.of(shaped.getType(), shaped.getId(), shaped.getWidth(), shaped.getHeight(),
                    ingredients, results, shaped.getUuid(), shaped.getTag(),
                    shaped.getPriority(), shaped.getNetId(), shaped.isAssumeSymmetry(), req);
        }
        if (recipe instanceof ShapelessRecipeData shapeless) {
            if (!supportsIngredients(shapeless.getIngredients(), clientProtocol)) return null;
            List<ItemDescriptorWithCount> ingredients = remapIngredients(shapeless.getIngredients());
            if (ingredients == null) return null;
            List<ItemData> results = remapResults(shapeless.getResults());
            if (results == null) return null;
            RecipeUnlockingRequirement req = sanitizeRequirement(shapeless.getRequirement(), clientProtocol);
            return ShapelessRecipeData.of(shapeless.getType(), shapeless.getId(),
                    ingredients, results, shapeless.getUuid(), shapeless.getTag(),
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
            ItemDescriptorWithCount template = remapIngredient(transform.getTemplate());
            ItemDescriptorWithCount base = remapIngredient(transform.getBase());
            ItemDescriptorWithCount addition = remapIngredient(transform.getAddition());
            if (template == null || base == null || addition == null) return null;
            return SmithingTransformRecipeData.of(transform.getId(), template,
                    base, addition, result, transform.getTag(), transform.getNetId());
        }
        if (recipe instanceof SmithingTrimRecipeData trim) {
            if (clientProtocol < 582) return null;
            if (!supportsDescriptor(trim.getTemplate(), clientProtocol)
                    || !supportsDescriptor(trim.getBase(), clientProtocol)
                    || !supportsDescriptor(trim.getAddition(), clientProtocol)) {
                return null;
            }
            ItemDescriptorWithCount template = remapIngredient(trim.getTemplate());
            ItemDescriptorWithCount base = remapIngredient(trim.getBase());
            ItemDescriptorWithCount addition = remapIngredient(trim.getAddition());
            if (template == null || base == null || addition == null) return null;
            return SmithingTrimRecipeData.of(trim.getId(), template, base, addition,
                    trim.getTag(), trim.getNetId());
        }
        if (recipe instanceof FurnaceRecipeData furnace) {
            ItemData result = remapRecipeItem(furnace.getResult());
            Integer targetInputId = remapItemIdToClient(furnace.getInputId());
            if (result == null || targetInputId == null) return null;
            return furnace.hasData()
                    ? FurnaceRecipeData.of(targetInputId, furnace.getInputData(), result, furnace.getTag())
                    : FurnaceRecipeData.of(targetInputId, result, furnace.getTag());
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
            if (def == null || def.getRuntimeId() == 0) return true;
            String id = def.getIdentifier();
            return items == null || id == null || "unknown".equals(id) || items.contains(id)
                    || renames.toClient(id) != null;
        }
        if (desc instanceof ItemTagDescriptor || desc instanceof MolangDescriptor || desc instanceof DeferredDescriptor) {
            return clientProtocol >= 554;
        }
        if (desc instanceof ComplexAliasDescriptor) {
            return clientProtocol >= 575;
        }
        return false;
    }

    private List<ItemDescriptorWithCount> remapIngredients(List<ItemDescriptorWithCount> ingredients) {
        List<ItemDescriptorWithCount> mapped = new ArrayList<>(ingredients.size());
        for (ItemDescriptorWithCount ingredient : ingredients) {
            ItemDescriptorWithCount next = remapIngredient(ingredient);
            if (next == null) return null;
            mapped.add(next);
        }
        return mapped;
    }

    private ItemDescriptorWithCount remapIngredient(ItemDescriptorWithCount ingredient) {
        if (ingredient == null || !(ingredient.getDescriptor() instanceof DefaultDescriptor descriptor)) {
            return ingredient;
        }
        ItemDefinition source = descriptor.getItemId();
        if (source == null || source.getRuntimeId() == 0 || source.getIdentifier() == null) return ingredient;
        // The encoder remaps recipes a second time. A legacy name such as minecraft:scute is unknown to
        // the server, so looking it up again would empty the ingredient and hang the recipe book.
        if (translated.contains(source)) return ingredient;
        ItemDefinition target = clientItems.get(source.getIdentifier());
        if (target == null) return null;
        ItemRenames.Alias alias = renames.toClient(source.getIdentifier());
        int aux = alias == null ? descriptor.getAuxValue() : alias.applyTo(descriptor.getAuxValue());
        return new ItemDescriptorWithCount(
                new DefaultDescriptor(target, aux, descriptor.getIdentifier()),
                ingredient.getCount());
    }

    private RecipeUnlockingRequirement sanitizeRequirement(RecipeUnlockingRequirement req, int clientProtocol) {
        if (req == null) return RecipeUnlockingRequirement.INVALID;
        if (!req.isInvalid() && !supportsIngredients(req.getIngredients(), clientProtocol)) {
            return ALWAYS_UNLOCKED;
        }
        return req;
    }

    private void remapMetadata(EntityDataMap metadata, long entity, TranslationContext context) {
        context.sanitizeEntityData(metadata);
        if (mapping == null) return;
        for (var entry : metadata.entrySet()) {
            if (entry.getValue() instanceof BlockDefinition block && !(block instanceof TranslatedBlockDefinition)) {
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
        if (translated.contains(item.getDefinition())) return item;
        String identifier = item.getDefinition().getIdentifier();
        ItemRenames.Alias alias = renames.toClient(identifier);
        if (items != null && !items.contains(identifier)
                && (alias == null || !clientItems.containsKey(identifier))) {
            return unknownSlotPlaceholder(item, identifier);
        }
        if (alias != null && alias.applyTo(item.getDamage()) != item.getDamage()) {
            item = item.toBuilder().damage(alias.applyTo(item.getDamage())).build();
        }
        ItemDefinition targetDefinition = clientItems.get(identifier);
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

    private ItemData unknownSlotPlaceholder(ItemData item, String identifier) {
        if (!item.isUsingNetId() || item.getNetId() == 0) {
            return ItemData.AIR;
        }
        ItemDefinition paper = clientItems.get("minecraft:paper");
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

    private ItemData toServer(ItemData item) {
        if (item == null || item.getDefinition() == null) return item;
        String clientName = item.getDefinition().getIdentifier();
        boolean split = renames.splitToServer(clientName, item.getDamage()) != null;
        ItemDefinition serverDefinition = serverItems.get(serverName(clientName, item.getDamage()));
        if (split && serverDefinition != null) {
            item = item.toBuilder().damage(0).build();
        }
        if (serverDefinition == null && items != null && !items.contains(item.getDefinition().getIdentifier())) {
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

    private void installServerItems(List<ItemDefinition> definitions, TranslationContext context) {
        for (ItemDefinition definition : definitions) {
            if (definition.getIdentifier() != null) {
                serverItems.put(definition.getIdentifier(), definition);
                serverItemsById.put(definition.getRuntimeId(), definition);
            }
        }
        context.serverItemDefinitions(new ArrayList<>(serverItems.values()));
    }

    private List<ItemDefinition> mapItemDefinitions(List<ItemDefinition> definitions) {
        List<ItemDefinition> target = new ArrayList<>(definitions.size());
        java.util.Map<String, ItemDefinition> byClientName = new java.util.HashMap<>();
        for (ItemDefinition definition : definitions) {
            String identifier = definition.getIdentifier();
            if (identifier == null) continue;
            String clientName = identifier;
            if (items != null && !items.contains(identifier)) {
                ItemRenames.Alias alias = renames.toClient(identifier);
                if (alias == null) continue;
                clientName = alias.name();
            }
            // Several server items may share one legacy definition (split by meta).
            ItemDefinition mapped = byClientName.get(clientName);
            if (mapped == null) {
                Integer runtimeId = itemPalette == null ? null : itemPalette.runtimeId(clientName);
                if (itemPalette != null && runtimeId == null && !definition.isComponentBased()) continue;
                int id = runtimeId == null ? definition.getRuntimeId() : runtimeId;
                mapped = new SimpleItemDefinition(clientName, id, definition.getVersion(),
                        definition.isComponentBased(), definition.getComponentData());
                byClientName.put(clientName, mapped);
                translated.add(mapped);
                target.add(mapped);
            }
            clientItems.put(identifier, mapped);
            clientItemsById.put(mapped.getRuntimeId(), mapped);
        }
        return target;
    }

    private void installClientItems(List<ItemDefinition> definitions, TranslationContext context) {
        context.clientItemDefinitions(clientItems.values().stream().distinct()
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new)));
    }

    private void filterEntityIdentifiers(AvailableEntityIdentifiersPacket packet) {
        if (entities == null || packet.getIdentifiers() == null
                || !packet.getIdentifiers().containsKey("idlist", NbtType.LIST)) return;
        NbtMap identifiers = packet.getIdentifiers();
        List<NbtMap> known = new ArrayList<>();
        for (NbtMap entry : identifiers.getList("idlist", NbtType.COMPOUND)) {
            if (entities.contains(entry.getString("id"))) {
                Integer runtimeId = entityRuntimeIds == null ? null : entityRuntimeIds.runtimeId(entry.getString("id"));
                known.add(runtimeId == null ? entry : entry.toBuilder().putInt("rid", runtimeId).build());
            }
        }
        packet.setIdentifiers(identifiers.toBuilder()
                .putList("idlist", NbtType.COMPOUND, known).build());
    }

    private void filterBiomeDefinitions(BiomeDefinitionListPacket packet) {
        if (biomes == null) return;
        if (packet.getDefinitions() != null) {
            NbtMap definitions = packet.getDefinitions();
            var builder = NbtMap.builder();
            definitions.forEach((name, value) -> {
                if (knownBiome(name)) builder.put(name, value);
            });
            packet.setDefinitions(builder.build());
        }
        if (packet.getBiomes() != null) {
            Map<String, org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitionData> definitions =
                    new HashMap<>(packet.getBiomes().getDefinitions());
            definitions.keySet().removeIf(name -> !knownBiome(name));
            packet.setBiomes(new BiomeDefinitions(definitions));
        }
    }

    private boolean knownBiome(String name) {
        if (biomes.contains(name)) return true;
        int namespace = name.indexOf(':');
        return namespace >= 0 && biomes.contains(name.substring(namespace + 1));
    }

    private static ItemData withBlock(ItemData item, UnaryOperator<Integer> map) {
        return item.toBuilder().blockDefinition(definition(map.apply(item.getBlockDefinition().getRuntimeId()))).build();
    }

    private static BlockDefinition definition(int id) {
        return new SimpleBlockDefinition("unknown", id, NbtMap.EMPTY);
    }
}
