package io.github.chernegasergiy.versionbridge.block;

import io.netty.buffer.ByteBuf;
import org.cloudburstmc.protocol.common.util.VarInts;

/** Rewrites only subchunk palettes; block indexes, biomes, and block entities are copied as is. */
public final class ChunkRewriter {

    public static ByteBuf rewrite(ByteBuf data, int subChunks, BlockMapping mapping) {
        ByteBuf in = data.duplicate();
        ByteBuf out = data.alloc().buffer(data.readableBytes() + 64);
        boolean done = false;
        try {
            for (int i = 0; i < subChunks; i++) {
                subChunk(in, out, mapping);
            }
            out.writeBytes(in);
            done = true;
            return out;
        } finally {
            if (!done) out.release();
        }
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
            throw new IllegalStateException("Невідома версія підчанка " + version);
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
