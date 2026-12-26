package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.protocol.bedrock.data.CodeBuilderCodeStatus;
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerSlotType;
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerType;
import org.cloudburstmc.protocol.bedrock.data.inventory.FullContainerName;
import org.cloudburstmc.protocol.bedrock.data.inventory.HandSlot;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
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
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.CodeBuilderSourcePacket;
import org.cloudburstmc.protocol.bedrock.packet.CommandBlockUpdatePacket;
import org.cloudburstmc.protocol.bedrock.packet.ContainerClosePacket;
import org.cloudburstmc.protocol.bedrock.packet.ContainerOpenPacket;
import org.cloudburstmc.protocol.bedrock.packet.CraftingEventPacket;
import org.cloudburstmc.protocol.bedrock.packet.EmotePacket;
import org.cloudburstmc.protocol.bedrock.packet.InventoryContentPacket;
import org.cloudburstmc.protocol.bedrock.packet.InventorySlotPacket;
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket;
import org.cloudburstmc.protocol.bedrock.packet.ItemStackRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.ItemStackResponsePacket;
import org.cloudburstmc.protocol.bedrock.packet.MobArmorEquipmentPacket;
import org.cloudburstmc.protocol.bedrock.packet.ModalFormResponsePacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerActionPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;
import java.util.Optional;

/**
 * Fills cross-version null fields that newer/older serializers dereference unconditionally
 * (container types on close, item-use transaction metadata, FullContainerName on stack requests/responses).
 */
public final class PacketNormalizer implements ProtocolStep {
    private final Map<Byte, ContainerType> openContainers = new HashMap<>();

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof StartGamePacket) {
            openContainers.clear();
        } else if (packet instanceof ContainerOpenPacket open) {
            if (open.getType() != null) {
                openContainers.put(open.getId(), open.getType());
            }
        } else if (packet instanceof ContainerClosePacket close) {
            ContainerType known = openContainers.remove(close.getId());
            if (close.getType() == null) {
                close.setType(known != null ? known : ContainerType.NONE);
            }
        } else if (packet instanceof ItemStackResponsePacket responses) {
            normalizeItemStackResponses(responses);
        } else if (packet instanceof InventorySlotPacket slot && slot.getContainerNameData() == null) {
            // Optional on 1.26.70, mandatory for the 1.21.30+ serializers of older clients.
            slot.setContainerNameData(new FullContainerName(ContainerSlotType.ANVIL_INPUT, null));
        } else if (packet instanceof InventoryContentPacket content && content.getContainerNameData() == null) {
            content.setContainerNameData(new FullContainerName(ContainerSlotType.ANVIL_INPUT, null));
        }
        out.accept(packet);
    }

    @Override
    public void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof CraftingEventPacket) {
            return;
        }
        if (packet instanceof ContainerClosePacket close) {
            ContainerType known = openContainers.remove(close.getId());
            if (close.getType() == null) {
                close.setType(known != null ? known : (close.getId() == 0 ? ContainerType.INVENTORY : ContainerType.NONE));
            }
        } else if (packet instanceof InventoryTransactionPacket tx) {
            if (tx.getHeadPosition() == null) {
                tx.setHeadPosition(tx.getPlayerPosition() != null ? tx.getPlayerPosition() : Vector3f.ZERO);
            }
            if (tx.getTriggerType() == null) {
                tx.setTriggerType(ItemUseTransaction.TriggerType.PLAYER_INPUT);
            }
            if (tx.getClientInteractPrediction() == null) {
                tx.setClientInteractPrediction(ItemUseTransaction.PredictedResult.SUCCESS);
            }
            if (tx.getHand() == null) {
                tx.setHand(HandSlot.MAINHAND);
            }
        } else if (packet instanceof PlayerAuthInputPacket input) {
            ItemUseTransaction use = input.getItemUseTransaction();
            if (use != null) {
                if (use.getTriggerType() == null) {
                    use.setTriggerType(ItemUseTransaction.TriggerType.PLAYER_INPUT);
                }
                if (use.getClientInteractPrediction() == null) {
                    use.setClientInteractPrediction(ItemUseTransaction.PredictedResult.SUCCESS);
                }
                if (use.getHand() == null) {
                    use.setHand(HandSlot.MAINHAND);
                }
            }
            if (input.getItemStackRequest() != null) {
                input.setItemStackRequest(normalizeItemStackRequest(input.getItemStackRequest()));
            }
        } else if (packet instanceof ItemStackRequestPacket requests) {
            requests.getRequests().replaceAll(PacketNormalizer::normalizeItemStackRequest);
        } else if (packet instanceof MobArmorEquipmentPacket armor) {
            if (armor.getBody() == null) {
                armor.setBody(ItemData.AIR);
            }
        } else if (packet instanceof CommandBlockUpdatePacket cmd) {
            if (cmd.getFilteredName() == null) {
                cmd.setFilteredName("");
            }
        } else if (packet instanceof ModalFormResponsePacket form) {
            if (form.getCancelReason() == null) {
                form.setCancelReason(Optional.empty());
            }
        } else if (packet instanceof EmotePacket emote) {
            if (emote.getXuid() == null) {
                emote.setXuid("");
            }
            if (emote.getPlatformId() == null) {
                emote.setPlatformId("");
            }
        } else if (packet instanceof CodeBuilderSourcePacket code) {
            if (code.getCodeStatus() == null) {
                code.setCodeStatus(CodeBuilderCodeStatus.NONE);
            }
        } else if (packet instanceof PlayerActionPacket action) {
            if (action.getResultPosition() == null) {
                action.setResultPosition(action.getBlockPosition() != null ? action.getBlockPosition() : Vector3i.ZERO);
            }
        }
        out.accept(packet);
    }

    private static ItemStackRequest normalizeItemStackRequest(ItemStackRequest request) {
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

    private static void normalizeItemStackResponses(ItemStackResponsePacket packet) {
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
