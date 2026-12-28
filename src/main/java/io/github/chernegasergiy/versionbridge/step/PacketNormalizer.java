package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.protocol.bedrock.data.CodeBuilderCodeStatus;
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerSlotType;
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerType;
import org.cloudburstmc.protocol.bedrock.data.inventory.FullContainerName;
import org.cloudburstmc.protocol.bedrock.data.inventory.HandSlot;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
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
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;

/**
 * Fills cross-version null fields that newer/older serializers dereference unconditionally
 * (container types on close, item-use transaction metadata, FullContainerName on stack requests/responses).
 */
public final class PacketNormalizer implements ProtocolStep {
    // Used when the server omits the optional name. ANVIL_INPUT is the first ContainerSlotType constant.
    private static final FullContainerName PLACEHOLDER_CONTAINER =
            new FullContainerName(ContainerSlotType.ANVIL_INPUT, null);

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
            ItemStackNormalizer.normalizeResponses(responses);
        } else if (packet instanceof InventorySlotPacket slot && slot.getContainerNameData() == null) {
            // Optional on 1.26.70, mandatory for the 1.21.30+ serializers of older clients.
            slot.setContainerNameData(PLACEHOLDER_CONTAINER);
        } else if (packet instanceof InventoryContentPacket content && content.getContainerNameData() == null) {
            content.setContainerNameData(PLACEHOLDER_CONTAINER);
        }
        if (packet instanceof TextPacket text) {
            normalizeText(text);
        }
        out.accept(packet);
    }

    @Override
    public void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof CraftingEventPacket) {
            return;
        }
        if (packet instanceof TextPacket text) {
            normalizeText(text);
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
                input.setItemStackRequest(ItemStackNormalizer.normalizeRequest(input.getItemStackRequest()));
            }
        } else if (packet instanceof ItemStackRequestPacket requests) {
            requests.getRequests().replaceAll(ItemStackNormalizer::normalizeRequest);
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

    private static void normalizeText(TextPacket text) {
        if (text.getType() == null) {
            text.setType(TextPacket.Type.RAW);
        }
        if (text.getSourceName() == null) {
            text.setSourceName("");
        }
        if (text.getMessage(CharSequence.class) == null) {
            text.setMessage("");
        }
        if (text.getXuid() == null) {
            text.setXuid("");
        }
        if (text.getPlatformChatId() == null) {
            text.setPlatformChatId("");
        }
    }
}
