package io.github.chernegasergiy.versionbridge.content;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

/** Numeric biome IDs known to a client at a given Bedrock protocol. */
public final class KnownBiomeIds {
    private static final int[] TABLES = {
            475, 486, 503,
            527, 534, 544, 545, 554, 557, 560, 567, 568, 575, 582, 589, 594, 618, 622, 630, 649, 662, 671,
            685, 686, 712, 729, 748, 766, 776, 786, 800, 818, 819, 827, 843, 844, 859, 860, 898,
            924, 944, 975, 1001, 2168, 2169, 2193, 2225, 2259
    };
    private static final Map<Integer, KnownBiomeIds> CACHE = new ConcurrentHashMap<>();

    private final BitSet known;

    private KnownBiomeIds(BitSet known) {
        this.known = known;
    }

    public boolean contains(int id) {
        return id >= 0 && known.get(id);
    }

    public int toClient(int id, int fallback) {
        return contains(id) ? id : fallback;
    }

    /** Returns null when no biome-ID table is bundled for the protocol. */
    public static KnownBiomeIds load(int protocol) {
        int selected = -1;
        for (int table : TABLES) {
            if (table <= protocol) selected = table;
        }
        if (selected < 0) return null;
        return CACHE.computeIfAbsent(selected, KnownBiomeIds::read);
    }

    private static KnownBiomeIds read(int selected) {
        InputStream resource = KnownBiomeIds.class.getResourceAsStream(
                "/content/biome-ids/" + selected + ".txt.gz");
        if (resource == null) return null;
        BitSet known = new BitSet();
        try (var reader = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(resource), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty()) {
                    int id = Integer.parseInt(line);
                    if (id >= 0) {
                        known.set(id);
                    }
                }
            }
            return new KnownBiomeIds(known);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
