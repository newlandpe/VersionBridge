package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.github.chernegasergiy.versionbridge.block.ChunkRewriter;
import io.github.chernegasergiy.versionbridge.content.KnownBiomeIds;
import io.netty.buffer.ByteBuf;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.data.BlockChangeEntry;
import org.cloudburstmc.protocol.bedrock.data.LevelEvent;
import org.cloudburstmc.protocol.bedrock.data.SoundEvent;
import org.cloudburstmc.protocol.bedrock.data.SubChunkData;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleBlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction;
import org.cloudburstmc.protocol.bedrock.packet.*;

/** Runs closest to the client: translates block IDs to the palette for its version. */
public final class BlockRemapStep implements ProtocolStep {
    private static final Set<LevelEvent> BLOCK_LEVEL_EVENTS = EnumSet.of(
            LevelEvent.PARTICLE_DESTROY_BLOCK,
            LevelEvent.PARTICLE_DESTROY_BLOCK_NO_SOUND,
            LevelEvent.PARTICLE_BREAK_BLOCK_DOWN,
            LevelEvent.PARTICLE_BREAK_BLOCK_UP,
            LevelEvent.PARTICLE_BREAK_BLOCK_NORTH,
            LevelEvent.PARTICLE_BREAK_BLOCK_SOUTH,
            LevelEvent.PARTICLE_BREAK_BLOCK_WEST,
            LevelEvent.PARTICLE_BREAK_BLOCK_EAST
    );
    private static final Set<SoundEvent> BLOCK_SOUND_EVENTS = EnumSet.of(
            SoundEvent.PLACE,
            SoundEvent.BREAK,
            SoundEvent.BREAK_BLOCK,
            SoundEvent.HIT,
            SoundEvent.STEP,
            SoundEvent.FALL,
            SoundEvent.LAND,
            SoundEvent.ITEM_USE_ON,
            SoundEvent.PLACE_IN_WATER,
            SoundEvent.BLOCK_BAMBOO_SAPLING_PLACE,
            SoundEvent.SCULK_PLACE,
            SoundEvent.SCULK_SENSOR_PLACE,
            SoundEvent.SCULK_SHRIEKER_PLACE
    );

    private BlockMapping mapping;
    private KnownBiomeIds biomeIds;
    private int dimension;

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof StartGamePacket start) {
            dimension = start.getDimensionId();
            biomeIds = KnownBiomeIds.load(context.clientProtocol());
            if (start.isBlockNetworkIdsHashed()) {
                mapping = BlockMapping.forProtocol(context.clientProtocol());
                start.setBlockRegistryChecksum(0);
            } else {
                context.warnOnce("Server does not use hashed block IDs: block translation disabled");
            }
        } else if (packet instanceof ChangeDimensionPacket change) {
            dimension = change.getDimension();
        } else if (mapping != null) {
            if (packet instanceof LevelChunkPacket chunk) {
                if (!chunk.isCachingEnabled()) {
                    int dim = chunk.getDimension() >= 0 ? chunk.getDimension() : dimension;
                    if (chunk.getSubChunksLength() > 0) {
                        ByteBuf old = chunk.getData();
                        chunk.setData(ChunkRewriter.rewriteChunk(old, chunk.getSubChunksLength(), dim, mapping, biomeIds));
                        old.release();
                    } else if (chunk.getSubChunksLength() < 0 && biomeIds != null) {
                        ByteBuf old = chunk.getData();
                        chunk.setData(ChunkRewriter.rewriteChunk(old, 0, dim, mapping, biomeIds));
                        old.release();
                    }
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
            } else if (packet instanceof LevelEventPacket event && event.getType() instanceof LevelEvent levelEvent) {
                if (BLOCK_LEVEL_EVENTS.contains(levelEvent)) {
                    event.setData(mapping.toClient(event.getData()));
                } else if (levelEvent == LevelEvent.PARTICLE_CRACK_BLOCK) {
                    int data = event.getData();
                    if (context.clientProtocol() >= 582) {
                        event.setData(mapping.toClient(data));
                    } else {
                        int face = data & 0xFF000000;
                        event.setData(face | (mapping.toClient(data & 0x00FFFFFF) & 0x00FFFFFF));
                    }
                }
            } else if (packet instanceof LevelSoundEventPacket sound) {
                sound.setExtraData(remapSoundExtraData(sound.getSound(), sound.getExtraData()));
            } else if (packet instanceof LevelSoundEvent2Packet sound) {
                sound.setExtraData(remapSoundExtraData(sound.getSound(), sound.getExtraData()));
            } else if (packet instanceof LevelSoundEvent1Packet sound) {
                sound.setExtraData(remapSoundExtraData(sound.getSound(), sound.getExtraData()));
            }
        }
        out.accept(packet);
    }

    @Override
    public void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof ClientCacheStatusPacket cache) {
            // Cached chunks cannot be rewritten.
            cache.setSupported(false);
        } else if (mapping != null) {
            ItemUseTransaction use = packet instanceof PlayerAuthInputPacket input ? input.getItemUseTransaction() : null;
            if (use != null && use.getBlockDefinition() != null) {
                use.setBlockDefinition(toServer(use.getBlockDefinition()));
            }
            if (packet instanceof InventoryTransactionPacket transaction && transaction.getBlockDefinition() != null) {
                transaction.setBlockDefinition(toServer(transaction.getBlockDefinition()));
            }
            if (packet instanceof LevelSoundEventPacket sound
                    && sound.getExtraData() != -1
                    && sound.getSound() != null
                    && BLOCK_SOUND_EVENTS.contains(sound.getSound())) {
                sound.setExtraData(mapping.toServer(sound.getExtraData()));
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

    private int remapSoundExtraData(SoundEvent sound, int extraData) {
        if (extraData == -1 || sound == null || !BLOCK_SOUND_EVENTS.contains(sound)) return extraData;
        return mapping.toClient(extraData);
    }

    private static BlockDefinition definition(int id) {
        return new SimpleBlockDefinition("unknown", id, NbtMap.EMPTY);
    }
}
