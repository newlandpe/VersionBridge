package io.github.chernegasergiy.versionbridge.block;

import io.github.chernegasergiy.versionbridge.content.KnownBiomeIds;
import io.github.chernegasergiy.versionbridge.content.LegacySignNbt;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufInputStream;
import io.netty.buffer.ByteBufOutputStream;
import java.io.IOException;
import org.cloudburstmc.nbt.NBTInputStream;
import org.cloudburstmc.nbt.NBTOutputStream;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtUtils;
import org.cloudburstmc.protocol.common.util.VarInts;

/** Rewrites subchunk block palettes, 3D biome palettes, and optional legacy sign block entities. */
public final class ChunkRewriter {

    public static ByteBuf rewrite(ByteBuf data, int subChunks, BlockMapping mapping) {
        return rewriteChunk(data, subChunks, 0, mapping, null, false);
    }

    public static ByteBuf rewriteChunk(ByteBuf data, int subChunks, int dimension,
                                       BlockMapping mapping, KnownBiomeIds biomes) {
        return rewriteChunk(data, subChunks, dimension, mapping, biomes, false);
    }

    public static ByteBuf rewriteChunk(ByteBuf data, int subChunks, int dimension,
                                       BlockMapping mapping, KnownBiomeIds biomes, boolean legacySigns) {
        return rewriteChunk(data, subChunks, dimension, mapping, biomes, legacySigns, false);
    }

    public static ByteBuf rewriteChunk(ByteBuf data, int subChunks, int dimension,
                                       BlockMapping mapping, KnownBiomeIds biomes,
                                       boolean legacySigns, boolean downgradeV9) {
        ByteBuf in = data.duplicate();
        ByteBuf out = data.alloc().buffer(data.readableBytes() + 64);
        boolean done = false;
        try {
            if (subChunks > 0 && mapping != null) {
                for (int i = 0; i < subChunks; i++) {
                    subChunk(in, out, mapping, downgradeV9);
                }
            }
            if (biomes != null && in.isReadable()) {
                rewriteBiomes(in, out, dimension, biomes);
            }
            if (legacySigns && in.isReadable()) {
                rewriteChunkTail(in, out);
            }
            out.writeBytes(in);
            done = true;
            return out;
        } finally {
            if (!done) out.release();
        }
    }

    public static ByteBuf rewriteSubChunk(ByteBuf data, BlockMapping mapping, boolean legacySigns) {
        return rewriteSubChunk(data, mapping, legacySigns, false);
    }

    public static ByteBuf rewriteSubChunk(ByteBuf data, BlockMapping mapping,
                                          boolean legacySigns, boolean downgradeV9) {
        ByteBuf in = data.duplicate();
        ByteBuf out = data.alloc().buffer(data.readableBytes() + 64);
        boolean done = false;
        try {
            subChunk(in, out, mapping, downgradeV9);
            if (legacySigns && in.isReadable()) {
                rewriteBlockEntities(in, out, in.readerIndex(), out.writerIndex());
            }
            out.writeBytes(in);
            done = true;
            return out;
        } finally {
            if (!done) out.release();
        }
    }

    private static void rewriteChunkTail(ByteBuf in, ByteBuf out) {
        int inMark = in.readerIndex();
        int outMark = out.writerIndex();
        try {
            int borderBlocks = in.readUnsignedByte();
            out.writeByte(borderBlocks);
            if (borderBlocks > 0) {
                if (in.readableBytes() < borderBlocks) {
                    rollback(in, out, inMark, outMark);
                    return;
                }
                out.writeBytes(in, borderBlocks);
            }
        } catch (RuntimeException e) {
            rollback(in, out, inMark, outMark);
            return;
        }
        if (in.isReadable()) {
            rewriteBlockEntities(in, out, inMark, outMark);
        }
    }

    private static void rewriteBlockEntities(ByteBuf in, ByteBuf out, int inMark, int outMark) {
        try {
            while (in.isReadable()) {
                Object tag;
                try (NBTInputStream reader = NbtUtils.createNetworkReader(new ByteBufInputStream(in))) {
                    tag = reader.readTag();
                }
                if (tag instanceof NbtMap nbt) {
                    tag = LegacySignNbt.convert(nbt);
                }
                try (NBTOutputStream writer = NbtUtils.createNetworkWriter(new ByteBufOutputStream(out))) {
                    writer.writeTag(tag);
                }
            }
        } catch (IOException | RuntimeException e) {
            rollback(in, out, inMark, outMark);
        }
    }

    private static void rewriteBiomes(ByteBuf in, ByteBuf out, int dimension, KnownBiomeIds biomes) {
        int sections = dimension == 1 ? 8 : (dimension == 2 ? 16 : 24);
        int fallback = dimension == 1 ? 8 : (dimension == 2 ? 9 : 1); // hell / the_end / plains
        int inMark = in.readerIndex();
        int outMark = out.writerIndex();
        try {
            for (int i = 0; i < sections; i++) {
                if (!in.isReadable()) {
                    rollback(in, out, inMark, outMark);
                    return;
                }
                int header = in.readUnsignedByte();
                out.writeByte(header);
                if (header == 0xFF) {
                    continue; // copy previous section
                }
                int bits = header >> 1;
                if (bits == 0) {
                    VarInts.writeInt(out, biomes.toClient(VarInts.readInt(in), fallback));
                } else if (bits == 1 || bits == 2 || bits == 3 || bits == 4
                        || bits == 5 || bits == 6 || bits == 8 || bits == 16) {
                    int perWord = 32 / bits;
                    int wordBytes = (4096 + perWord - 1) / perWord * 4;
                    if (in.readableBytes() < wordBytes) {
                        rollback(in, out, inMark, outMark);
                        return;
                    }
                    out.writeBytes(in, wordBytes);
                    int size = VarInts.readInt(in);
                    if (size < 0 || size > 4096) {
                        rollback(in, out, inMark, outMark);
                        return;
                    }
                    VarInts.writeInt(out, size);
                    for (int p = 0; p < size; p++) {
                        VarInts.writeInt(out, biomes.toClient(VarInts.readInt(in), fallback));
                    }
                } else {
                    rollback(in, out, inMark, outMark);
                    return;
                }
            }
        } catch (RuntimeException e) {
            rollback(in, out, inMark, outMark);
        }
    }

    private static void rollback(ByteBuf in, ByteBuf out, int inMark, int outMark) {
        in.readerIndex(inMark);
        out.writerIndex(outMark);
    }

    private static void subChunk(ByteBuf in, ByteBuf out, BlockMapping mapping, boolean downgradeV9) {
        int version = in.readUnsignedByte();
        int storages = 1;
        if (version == 8 || version == 9) {
            out.writeByte(version == 9 && downgradeV9 ? 8 : version);
            storages = in.readUnsignedByte();
            out.writeByte(storages);
            if (version == 9) {
                byte yIndex = in.readByte();
                if (!downgradeV9) out.writeByte(yIndex);
            }
        } else if (version == 1) {
            out.writeByte(version);
        } else {
            throw new IllegalStateException("Unknown subchunk version " + version);
        }
        for (int i = 0; i < storages; i++) {
            storage(in, out, mapping);
        }
    }

    private static void storage(ByteBuf in, ByteBuf out, BlockMapping mapping) {
        int header = in.readUnsignedByte();
        out.writeByte(header);
        int bits = header >> 1;
        int size = 1;
        if (bits != 0) {
            int perWord = 32 / bits;
            out.writeBytes(in, (4096 + perWord - 1) / perWord * 4);
            size = VarInts.readInt(in);
            VarInts.writeInt(out, size);
        }
        for (int i = 0; i < size; i++) {
            VarInts.writeInt(out, mapping.toClient(VarInts.readInt(in)));
        }
    }

    private ChunkRewriter() {
    }
}
