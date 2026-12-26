package io.github.chernegasergiy.versionbridge.core;

import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.ObjIntConsumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ItemDescriptorWithCount;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.ItemStackRequest;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.AutoCraftRecipeAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.CraftResultsDeprecatedAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.ItemStackRequestAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryActionData;
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket;
import org.cloudburstmc.protocol.common.util.TriConsumer;

/**
 * Direct forwarding decorator over BedrockCodecHelper that intercepts item, ingredient,
 * entity metadata, inventory action, and item stack request writes without reflection.
 */
final class TranslatingCodecHelper extends ForwardingBedrockCodecHelper {
    private final UnaryOperator<ItemData> itemRemapper;
    private final UnaryOperator<ItemDescriptorWithCount> ingredientRemapper;
    private final Consumer<EntityDataMap> entityDataSanitizer;

    private TranslatingCodecHelper(
            BedrockCodecHelper delegate,
            UnaryOperator<ItemData> itemRemapper,
            UnaryOperator<ItemDescriptorWithCount> ingredientRemapper,
            Consumer<EntityDataMap> entityDataSanitizer
    ) {
        super(delegate);
        this.itemRemapper = itemRemapper;
        this.ingredientRemapper = ingredientRemapper;
        this.entityDataSanitizer = entityDataSanitizer;
    }

    static BedrockCodecHelper wrap(
            BedrockCodecHelper delegate,
            UnaryOperator<ItemData> itemRemapper,
            UnaryOperator<ItemDescriptorWithCount> ingredientRemapper,
            Consumer<EntityDataMap> entityDataSanitizer
    ) {
        return new TranslatingCodecHelper(delegate, itemRemapper, ingredientRemapper, entityDataSanitizer);
    }

    private ItemData remapItem(ItemData item) {
        ItemData mapped = itemRemapper.apply(item);
        return mapped != null ? mapped : ItemData.AIR;
    }

    private ItemDescriptorWithCount remapIngredient(ItemDescriptorWithCount ingredient) {
        ItemDescriptorWithCount mapped = ingredientRemapper.apply(ingredient);
        return mapped != null ? mapped : ItemDescriptorWithCount.EMPTY;
    }

    @Override
    public void writeItem(ByteBuf buf, ItemData item) {
        super.writeItem(buf, remapItem(item));
    }

    @Override
    public void writeNetItem(ByteBuf buf, ItemData item) {
        super.writeNetItem(buf, remapItem(item));
    }

    @Override
    public void writeNetworkItemStackDescriptor(ByteBuf buf, ItemData item) {
        super.writeNetworkItemStackDescriptor(buf, remapItem(item));
    }

    @Override
    public void writeItemInstance(ByteBuf buf, ItemData item) {
        super.writeItemInstance(buf, remapItem(item));
    }

    @Override
    public void writeIngredient(ByteBuf buf, ItemDescriptorWithCount ingredient) {
        super.writeIngredient(buf, remapIngredient(ingredient));
    }

    @Override
    public void writeEntityData(ByteBuf buf, EntityDataMap entityData) {
        if (entityData != null) {
            entityDataSanitizer.accept(entityData);
        }
        super.writeEntityData(buf, entityData);
    }

    @Override
    public void writeItemUse(ByteBuf buf, InventoryTransactionPacket packet) {
        if (packet != null && packet.getItemInHand() != null) {
            ItemData current = packet.getItemInHand();
            ItemData mapped = remapItem(current);
            if (mapped != current) {
                packet.setItemInHand(mapped);
            }
        }
        super.writeItemUse(buf, packet);
    }

    @Override
    public void writeInventoryActions(ByteBuf buf, List<InventoryActionData> actions, boolean hasNetworkIds) {
        if (actions == null || actions.isEmpty()) {
            super.writeInventoryActions(buf, actions, hasNetworkIds);
            return;
        }
        List<InventoryActionData> mapped = null;
        for (int i = 0; i < actions.size(); i++) {
            InventoryActionData action = actions.get(i);
            ItemData from = action.getFromItem();
            ItemData to = action.getToItem();
            ItemData mappedFrom = remapItem(from);
            ItemData mappedTo = remapItem(to);
            if (mappedFrom != from || mappedTo != to) {
                if (mapped == null) {
                    mapped = new ArrayList<>(actions);
                }
                mapped.set(i, new InventoryActionData(
                        action.getSource(), action.getSlot(), mappedFrom, mappedTo, action.getStackNetworkId()));
            }
        }
        super.writeInventoryActions(buf, mapped != null ? mapped : actions, hasNetworkIds);
    }

    @Override
    public void writeItemStackRequest(ByteBuf buf, ItemStackRequest request) {
        if (request == null || request.getActions() == null || request.getActions().length == 0) {
            super.writeItemStackRequest(buf, request);
            return;
        }
        ItemStackRequestAction[] src = request.getActions();
        ItemStackRequestAction[] mappedActions = null;
        for (int i = 0; i < src.length; i++) {
            ItemStackRequestAction action = src[i];
            ItemStackRequestAction mappedAction = remapRequestAction(action);
            if (mappedAction != action) {
                if (mappedActions == null) {
                    mappedActions = src.clone();
                }
                mappedActions[i] = mappedAction;
            }
        }
        ItemStackRequest mappedRequest = mappedActions == null ? request
                : new ItemStackRequest(request.getRequestId(), mappedActions,
                        request.getFilterStrings(), request.getTextProcessingEventOrigin());
        super.writeItemStackRequest(buf, mappedRequest);
    }

    private ItemStackRequestAction remapRequestAction(ItemStackRequestAction action) {
        if (action instanceof CraftResultsDeprecatedAction craft) {
            ItemData[] items = craft.getResultItems();
            if (items == null || items.length == 0) {
                return action;
            }
            ItemData[] mapped = null;
            for (int i = 0; i < items.length; i++) {
                ItemData next = remapItem(items[i]);
                if (next != items[i]) {
                    if (mapped == null) {
                        mapped = items.clone();
                    }
                    mapped[i] = next;
                }
            }
            return mapped == null ? action : new CraftResultsDeprecatedAction(mapped, craft.getTimesCrafted());
        }
        if (action instanceof AutoCraftRecipeAction auto) {
            List<ItemDescriptorWithCount> ingredients = auto.getIngredients();
            if (ingredients == null || ingredients.isEmpty()) {
                return action;
            }
            List<ItemDescriptorWithCount> mapped = null;
            for (int i = 0; i < ingredients.size(); i++) {
                ItemDescriptorWithCount current = ingredients.get(i);
                ItemDescriptorWithCount next = remapIngredient(current);
                if (next != current) {
                    if (mapped == null) {
                        mapped = new ArrayList<>(ingredients);
                    }
                    mapped.set(i, next);
                }
            }
            return mapped == null ? action
                    : new AutoCraftRecipeAction(auto.getRecipeNetworkId(), auto.getTimesCrafted(),
                            mapped, auto.getNumberOfRequestedCrafts());
        }
        return action;
    }

    @Override
    public <T> void writeArray(ByteBuf buf, Collection<T> array, TriConsumer<ByteBuf, BedrockCodecHelper, T> consumer) {
        super.writeArray(buf, array, (b, h, v) -> consumer.accept(b, this, v));
    }

    @Override
    public <T> void writeArray(ByteBuf buf, Collection<T> array, ObjIntConsumer<ByteBuf> lengthWriter,
                               TriConsumer<ByteBuf, BedrockCodecHelper, T> consumer) {
        super.writeArray(buf, array, lengthWriter, (b, h, v) -> consumer.accept(b, this, v));
    }

    @Override
    public <T> void writeArray(ByteBuf buf, T[] array, TriConsumer<ByteBuf, BedrockCodecHelper, T> consumer) {
        super.writeArray(buf, array, (b, h, v) -> consumer.accept(b, this, v));
    }

    @Override
    public <T> void writeOptional(ByteBuf buf, Predicate<T> isPresent, T object,
                                  TriConsumer<ByteBuf, BedrockCodecHelper, T> consumer) {
        super.writeOptional(buf, isPresent, object, (b, h, v) -> consumer.accept(b, this, v));
    }

    @Override
    public <T> void writeOptionalNull(ByteBuf buf, T object, TriConsumer<ByteBuf, BedrockCodecHelper, T> consumer) {
        super.writeOptionalNull(buf, object, (b, h, v) -> consumer.accept(b, this, v));
    }
}
