package io.github.chernegasergiy.versionbridge.block;

import io.github.chernegasergiy.versionbridge.content.KnownBiomeIds;
import io.netty.buffer.ByteBuf;
import org.cloudburstmc.protocol.common.util.VarInts;

/** Rewrites subchunk block palettes and optional 3D biome palettes; indexes and block entities are copied as is. */
public final class ChunkRewriter {

    public static ByteBuf rewrite(ByteBuf data, int subChunks, BlockMapping mapping) {
        return rewriteChunk(data, subChunks, 0, mapping, null);
    }

    public static ByteBuf rewriteChunk(ByteBuf data, int subChunks, int dimension,
                                       BlockMapping mapping, KnownBiomeIds biomes) {
        ByteBuf in = data.duplicate();
        ByteBuf out = data.alloc().buffer(data.readableBytes() + 64);
        boolean done = false;
        try {
            if (subChunks > 0 && mapping != null) {
                for (int i = 0; i < subChunks; i++) {
                    subChunk(in, out, mapping);
                }
            }
            if (biomes != null && in.isReadable()) {
                rewriteBiomes(in, out, dimension, biomes);
            }
            out.writeBytes(in);
            done = true;
            return out;
        } finally {
            if (!done) out.release();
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

    private static void subChunk(ByteBuf in, ByteBuf out, BlockMapping mapping) {
        int version = in.readUnsignedByte();
        out.writeByte(version);
        int storages = 1;
        if (version == 8 || version == 9) {
            storages = in.readUnsignedByte();
            out.writeByte(storages);
            if (version == 9) out.writeByte(in.readByte());
        } else if (version != 1) {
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
