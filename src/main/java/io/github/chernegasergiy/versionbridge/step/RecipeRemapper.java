package io.github.chernegasergiy.versionbridge.step;

import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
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
import org.cloudburstmc.protocol.bedrock.packet.*;

/** Filters and translates crafting data for clients that lack some items or descriptor types. */
final class RecipeRemapper {
    private static final RecipeUnlockingRequirement ALWAYS_UNLOCKED =
            new RecipeUnlockingRequirement(RecipeUnlockingRequirement.UnlockingContext.ALWAYS_UNLOCKED);

    private final ItemTable table;
    private final ItemTranslator translator;

    RecipeRemapper(ItemTable table, ItemTranslator translator) {
        this.table = table;
        this.translator = translator;
    }

    void remapCraftingData(CraftingDataPacket crafting, int clientProtocol) {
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
            Integer input = table.remapItemIdToClient(mix.getInputId());
            Integer reagent = table.remapItemIdToClient(mix.getReagentId());
            Integer output = table.remapItemIdToClient(mix.getOutputId());
            if (input == null || reagent == null || output == null) continue;
            kept.add(new PotionMixData(input, table.clientMeta(mix.getInputId(), mix.getInputMeta()),
                    reagent, table.clientMeta(mix.getReagentId(), mix.getReagentMeta()),
                    output, table.clientMeta(mix.getOutputId(), mix.getOutputMeta())));
        }
        mixes.clear();
        mixes.addAll(kept);
    }

    private void remapContainerMixes(List<ContainerMixData> mixes) {
        if (mixes.isEmpty()) return;
        List<ContainerMixData> kept = new ArrayList<>(mixes.size());
        for (ContainerMixData mix : mixes) {
            Integer input = table.remapItemIdToClient(mix.getInputId());
            Integer reagent = table.remapItemIdToClient(mix.getReagentId());
            Integer output = table.remapItemIdToClient(mix.getOutputId());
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
            int inputMeta = table.clientMeta(inputItemId, rawInput & 0x7FFF);
            Integer mappedInput = table.remapItemIdToClient(inputItemId);
            if (mappedInput == null) continue;
            Object2IntMap<ItemDefinition> counts = new Object2IntOpenHashMap<>();
            boolean valid = true;
            for (Object2IntMap.Entry<ItemDefinition> entry : reducer.getItemCounts().object2IntEntrySet()) {
                ItemDefinition src = entry.getKey();
                if (src == null || src.getIdentifier() == null) {
                    valid = false;
                    break;
                }
                ItemDefinition target = table.clientItem(src.getIdentifier());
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
            ItemDescriptorWithCount template = translator.remapIngredient(transform.getTemplate());
            ItemDescriptorWithCount base = translator.remapIngredient(transform.getBase());
            ItemDescriptorWithCount addition = translator.remapIngredient(transform.getAddition());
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
            ItemDescriptorWithCount template = translator.remapIngredient(trim.getTemplate());
            ItemDescriptorWithCount base = translator.remapIngredient(trim.getBase());
            ItemDescriptorWithCount addition = translator.remapIngredient(trim.getAddition());
            if (template == null || base == null || addition == null) return null;
            return SmithingTrimRecipeData.of(trim.getId(), template, base, addition,
                    trim.getTag(), trim.getNetId());
        }
        if (recipe instanceof FurnaceRecipeData furnace) {
            ItemData result = remapRecipeItem(furnace.getResult());
            Integer targetInputId = table.remapItemIdToClient(furnace.getInputId());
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
        ItemData remapped = translator.toClient(item);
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
            return id == null || "unknown".equals(id) || table.isKnown(id)
                    || table.renames().toClient(id) != null;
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
            ItemDescriptorWithCount next = translator.remapIngredient(ingredient);
            if (next == null) return null;
            mapped.add(next);
        }
        return mapped;
    }

    private RecipeUnlockingRequirement sanitizeRequirement(RecipeUnlockingRequirement req, int clientProtocol) {
        if (req == null) return RecipeUnlockingRequirement.INVALID;
        if (!req.isInvalid() && !supportsIngredients(req.getIngredients(), clientProtocol)) {
            return ALWAYS_UNLOCKED;
        }
        return req;
    }
}
