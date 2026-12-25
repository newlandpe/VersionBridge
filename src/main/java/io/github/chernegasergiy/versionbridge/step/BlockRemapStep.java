package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.github.chernegasergiy.versionbridge.block.ChunkRewriter;
import io.netty.buffer.ByteBuf;
import java.util.List;
import java.util.function.Consumer;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.data.BlockChangeEntry;
import org.cloudburstmc.protocol.bedrock.data.SubChunkData;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleBlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** Стоїть найближче до клієнта: перекладає ID блоків у палітру його версії. */
public final class BlockRemapStep implements ProtocolStep {
    private BlockMapping mapping;

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof StartGamePacket start) {
            if (start.isBlockNetworkIdsHashed()) {
                mapping = BlockMapping.forProtocol(context.clientProtocol());
                start.setBlockRegistryChecksum(0);
            } else {
                context.warnOnce("Сервер без хешованих ID блоків: переклад блоків вимкнено");
            }
        } else if (mapping != null) {
            if (packet instanceof LevelChunkPacket chunk) {
                // Від'ємна кількість означає режим запитів: тут лише біоми.
                if (chunk.getSubChunksLength() > 0 && !chunk.isCachingEnabled()) {
                    ByteBuf old = chunk.getData();
                    chunk.setData(ChunkRewriter.rewrite(old, chunk.getSubChunksLength(), mapping));
                    old.release();
                }
            } else if (packet instanceof SubChunkPacket sub && !sub.isCacheEnabled()) {
                for (SubChunkData data : sub.getSubChunks()) {
                    ByteBuf old = data.getData();
                    if (old != null && old.isReadable()) {
                        data.setData(ChunkRewriter.rewrite(old, 1, mapping));
                        old.release();
                    }
                }
            } else if (packet instanceof UpdateBlockPacket update) {
                update.setDefinition(toClient(update.getDefinition()));
            } else if (packet instanceof UpdateSubChunkBlocksPacket update) {
                remap(update.getStandardBlocks());
                remap(update.getExtraBlocks());
            }
        }
        out.accept(packet);
    }

    @Override
    public void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof ClientCacheStatusPacket cache) {
            // Кешовані чанки неможливо переписати.
            cache.setSupported(false);
        } else if (mapping != null) {
            ItemUseTransaction use = packet instanceof PlayerAuthInputPacket input ? input.getItemUseTransaction() : null;
            if (use != null && use.getBlockDefinition() != null) {
                use.setBlockDefinition(toServer(use.getBlockDefinition()));
            }
            if (packet instanceof InventoryTransactionPacket transaction && transaction.getBlockDefinition() != null) {
                transaction.setBlockDefinition(toServer(transaction.getBlockDefinition()));
            }
        }
        out.accept(packet);
    }

    private void remap(List<BlockChangeEntry> entries) {
        entries.replaceAll(e -> new BlockChangeEntry(e.getPosition(), toClient(e.getDefinition()),
                e.getUpdateFlags(), e.getMessageEntityId(), e.getMessageType()));
    }

    private BlockDefinition toClient(BlockDefinition block) {
        return definition(mapping.toClient(block.getRuntimeId()));
    }

    private BlockDefinition toServer(BlockDefinition block) {
        return definition(mapping.toServer(block.getRuntimeId()));
    }

    private static BlockDefinition definition(int id) {
        return new SimpleBlockDefinition("unknown", id, NbtMap.EMPTY);
    }
}
