package io.github.chernegasergiy.versionbridge.step;

import java.util.ArrayList;
import java.util.List;
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerSlotType;
import org.cloudburstmc.protocol.bedrock.data.inventory.FullContainerName;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.ItemStackRequest;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.ItemStackRequestSlotData;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.AutoCraftRecipeAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.ConsumeAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.CraftCreativeAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.CraftGrindstoneAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.CraftLoomAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.CraftRecipeAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.DestroyAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.DropAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.ItemStackRequestAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.PlaceAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.SwapAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.TakeAction;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.response.ItemStackResponse;
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.response.ItemStackResponseContainer;
import org.cloudburstmc.protocol.bedrock.packet.ItemStackResponsePacket;

/** Fills the container fields that item stack request and response serializers require. */
final class ItemStackNormalizer {
    private ItemStackNormalizer() {
    }

    static ItemStackRequest normalizeRequest(ItemStackRequest request) {
        ItemStackRequestAction[] src = request.getActions();
        ItemStackRequestAction[] actions = src.clone();
        boolean changed = false;
        for (int i = 0; i < actions.length; i++) {
            ItemStackRequestAction next = normalizeAction(actions[i]);
            if (next != actions[i]) {
                actions[i] = next;
                changed = true;
            }
        }
        if (!changed) {
            return request;
        }
        return new ItemStackRequest(request.getRequestId(), actions, request.getFilterStrings(),
                request.getTextProcessingEventOrigin());
    }

    private static ItemStackRequestAction normalizeAction(ItemStackRequestAction action) {
        if (action instanceof PlaceAction place) {
            ItemStackRequestSlotData src = normalizeSlot(place.getSource());
            ItemStackRequestSlotData dst = normalizeSlot(place.getDestination());
            return (src == place.getSource() && dst == place.getDestination())
                    ? action : new PlaceAction(place.getCount(), src, dst);
        }
        if (action instanceof TakeAction take) {
            ItemStackRequestSlotData src = normalizeSlot(take.getSource());
            ItemStackRequestSlotData dst = normalizeSlot(take.getDestination());
            return (src == take.getSource() && dst == take.getDestination())
                    ? action : new TakeAction(take.getCount(), src, dst);
        }
        if (action instanceof SwapAction swap) {
            ItemStackRequestSlotData src = normalizeSlot(swap.getSource());
            ItemStackRequestSlotData dst = normalizeSlot(swap.getDestination());
            return (src == swap.getSource() && dst == swap.getDestination())
                    ? action : new SwapAction(src, dst);
        }
        if (action instanceof DropAction drop) {
            ItemStackRequestSlotData src = normalizeSlot(drop.getSource());
            return src == drop.getSource() ? action : new DropAction(drop.getCount(), src, drop.isRandomly());
        }
        if (action instanceof DestroyAction destroy) {
            ItemStackRequestSlotData src = normalizeSlot(destroy.getSource());
            return src == destroy.getSource() ? action : new DestroyAction(destroy.getCount(), src);
        }
        if (action instanceof ConsumeAction consume) {
            ItemStackRequestSlotData src = normalizeSlot(consume.getSource());
            return src == consume.getSource() ? action : new ConsumeAction(consume.getCount(), src);
        }
        if (action instanceof CraftCreativeAction creative && creative.getNumberOfRequestedCrafts() <= 0) {
            return new CraftCreativeAction(creative.getCreativeItemNetworkId(), 1);
        }
        if (action instanceof CraftRecipeAction craft && craft.getNumberOfRequestedCrafts() <= 0) {
            return new CraftRecipeAction(craft.getRecipeNetworkId(), 1);
        }
        if (action instanceof CraftGrindstoneAction grind && grind.getNumberOfRequestedCrafts() <= 0) {
            return new CraftGrindstoneAction(grind.getRecipeNetworkId(), 1, grind.getRepairCost());
        }
        if (action instanceof AutoCraftRecipeAction auto && auto.getNumberOfRequestedCrafts() <= 0) {
            return new AutoCraftRecipeAction(auto.getRecipeNetworkId(), auto.getTimesCrafted(),
                    auto.getIngredients(), 1);
        }
        if (action instanceof CraftLoomAction loom && loom.getTimesCrafted() <= 0) {
            return new CraftLoomAction(loom.getPatternId(), 1);
        }
        return action;
    }

    private static ItemStackRequestSlotData normalizeSlot(ItemStackRequestSlotData slot) {
        if (slot == null) {
            return null;
        }
        ContainerSlotType type = slot.getContainer();
        FullContainerName name = slot.getContainerName();
        if (name == null && type != null) {
            return new ItemStackRequestSlotData(type, slot.getSlot(), slot.getStackNetworkId(),
                    new FullContainerName(type, null));
        }
        if (type == null && name != null && name.getContainer() != null) {
            return new ItemStackRequestSlotData(name.getContainer(), slot.getSlot(), slot.getStackNetworkId(), name);
        }
        return slot;
    }

    static void normalizeResponses(ItemStackResponsePacket packet) {
        List<ItemStackResponse> entries = packet.getEntries();
        for (int i = 0; i < entries.size(); i++) {
            ItemStackResponse response = entries.get(i);
            if (response.getContainers() == null || response.getContainers().isEmpty()) {
                continue;
            }
            List<ItemStackResponseContainer> containers = response.getContainers();
            boolean changed = false;
            List<ItemStackResponseContainer> nextContainers = new ArrayList<>(containers.size());
            for (ItemStackResponseContainer c : containers) {
                ContainerSlotType type = c.getContainer();
                FullContainerName name = c.getContainerName();
                if (type == null && name != null && name.getContainer() != null) {
                    nextContainers.add(new ItemStackResponseContainer(name.getContainer(), c.getItems(), name));
                    changed = true;
                } else if (name == null && type != null) {
                    nextContainers.add(new ItemStackResponseContainer(type, c.getItems(), new FullContainerName(type, null)));
                    changed = true;
                } else {
                    nextContainers.add(c);
                }
            }
            if (changed) {
                entries.set(i, new ItemStackResponse(response.getResult(), response.getRequestId(), nextContainers));
            }
        }
    }
}
