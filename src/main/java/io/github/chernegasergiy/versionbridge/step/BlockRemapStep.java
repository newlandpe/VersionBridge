package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.ProtocolVersions;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.github.chernegasergiy.versionbridge.block.ChunkRewriter;
import io.github.chernegasergiy.versionbridge.content.KnownBiomeIds;
import io.netty.buffer.ByteBuf;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Consumer;
import org.cloudburstmc.protocol.bedrock.data.LevelEvent;
import org.cloudburstmc.protocol.bedrock.data.SoundEvent;
import org.cloudburstmc.protocol.bedrock.data.SubChunkData;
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
                context.blockMapping(mapping);
                start.setBlockRegistryChecksum(0);
            } else {
                context.warnOnce("Server does not use hashed block IDs: block translation disabled");
            }
        } else if (packet instanceof ChangeDimensionPacket change) {
            dimension = change.getDimension();
        } else if (mapping != null) {
            remapBlocks(packet, context.clientProtocol());
        }
        out.accept(packet);
    }

    @Override
    public void serverbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof ClientCacheStatusPacket cache) {
            // Cached chunks cannot be rewritten.
            cache.setSupported(false);
        } else if (mapping != null) {
            if (packet instanceof LevelSoundEventPacket sound
                    && sound.getExtraData() != -1
                    && sound.getSound() != null
                    && BLOCK_SOUND_EVENTS.contains(sound.getSound())) {
                sound.setExtraData(mapping.toServer(sound.getExtraData()));
            }
        }
        out.accept(packet);
    }

    private void remapBlocks(BedrockPacket packet, int protocol) {
        if (packet instanceof LevelChunkPacket chunk) {
            remapChunk(chunk, protocol);
        } else if (packet instanceof SubChunkPacket sub) {
            remapSubChunks(sub, protocol);
        } else if (packet instanceof LevelEventPacket event && event.getType() instanceof LevelEvent type) {
            remapLevelEvent(event, type, protocol);
        } else if (packet instanceof LevelSoundEventPacket sound) {
            sound.setExtraData(remapSoundExtraData(sound.getSound(), sound.getExtraData()));
        } else if (packet instanceof LevelSoundEvent2Packet sound) {
            sound.setExtraData(remapSoundExtraData(sound.getSound(), sound.getExtraData()));
        } else if (packet instanceof LevelSoundEvent1Packet sound) {
            sound.setExtraData(remapSoundExtraData(sound.getSound(), sound.getExtraData()));
        }
    }

    private void remapChunk(LevelChunkPacket chunk, int protocol) {
        if (chunk.isCachingEnabled()) {
            return;
        }
        int subChunks = chunk.getSubChunksLength();
        boolean legacySigns = protocol < ProtocolVersions.V1_20_0;
        // A negative length means sub-chunks arrive separately; only biomes and signs are inline.
        if (subChunks == 0 || (subChunks < 0 && biomeIds == null && !legacySigns)) {
            return;
        }
        int chunkDimension = chunk.getDimension() >= 0 ? chunk.getDimension() : dimension;
        ByteBuf old = chunk.getData();
        chunk.setData(ChunkRewriter.rewriteChunk(old, Math.max(subChunks, 0), chunkDimension, mapping, biomeIds,
                legacySigns, protocol < ProtocolVersions.V1_18_10));
        old.release();
    }

    private void remapSubChunks(SubChunkPacket packet, int protocol) {
        if (packet.isCacheEnabled()) {
            return;
        }
        boolean legacySigns = protocol < ProtocolVersions.V1_20_0;
        boolean downgradeV9 = protocol < ProtocolVersions.V1_18_10;
        for (SubChunkData data : packet.getSubChunks()) {
            ByteBuf old = data.getData();
            if (old != null && old.isReadable()) {
                data.setData(ChunkRewriter.rewriteSubChunk(old, mapping, legacySigns, downgradeV9));
                old.release();
            }
        }
    }

    private void remapLevelEvent(LevelEventPacket event, LevelEvent type, int protocol) {
        int data = event.getData();
        if (BLOCK_LEVEL_EVENTS.contains(type)) {
            event.setData(mapping.toClient(data));
        } else if (type == LevelEvent.PARTICLE_CRACK_BLOCK) {
            if (protocol >= ProtocolVersions.V1_19_80) {
                event.setData(mapping.toClient(data));
            } else {
                // Older clients pack the block face into the top byte.
                int face = data & 0xFF000000;
                event.setData(face | (mapping.toClient(data & 0x00FFFFFF) & 0x00FFFFFF));
            }
        }
    }

    private int remapSoundExtraData(SoundEvent sound, int extraData) {
        if (extraData == -1 || sound == null || !BLOCK_SOUND_EVENTS.contains(sound)) return extraData;
        return mapping.toClient(extraData);
    }
}
