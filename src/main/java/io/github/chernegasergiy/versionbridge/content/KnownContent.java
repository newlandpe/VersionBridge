package io.github.chernegasergiy.versionbridge.content;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

/** Names of items or entities known to a client at a given version. */
public final class KnownContent {
    private static final int[] TABLES = {
            475, 486, 503,
            527, 534, 544, 545, 554, 557, 560, 567, 568, 575, 582, 589, 594, 618, 622, 630, 649, 662, 671,
            685, 686, 712, 729, 748, 766, 776, 786, 800, 818, 819, 827, 843, 844, 859, 860, 898,
            924, 944, 975, 1001, 2168, 2169, 2193, 2225, 2259
    };
    private static final int[] BLOCK_TABLES = {
            475, 486, 503,
            527, 534, 544, 554, 557, 560, 567, 575, 582, 589, 594, 618, 622, 630, 649, 662, 671,
            685, 712, 729, 748, 766, 776, 786, 800, 818, 819, 844, 859, 898, 924, 944, 975, 1001,
            2168, 2193, 2225
    };
    private final Set<String> names;

    private KnownContent(Set<String> names) {
        this.names = names;
    }

    static int[] tables() {
        return TABLES;
    }

    public boolean contains(String name) {
        return names.contains(name);
    }

    /** @return null if the table has not been generated yet */
    public static KnownContent load(String kind, int protocol) {
        int[] tables = "blocks".equals(kind) ? BLOCK_TABLES : TABLES;
        int best = tables[0];
        for (int table : tables) {
            if (table <= protocol) best = table;
        }
        InputStream resource = KnownContent.class.getResourceAsStream("/content/" + kind + "/" + best + ".txt.gz");
        if (resource == null) return null;
        try (var reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(resource), StandardCharsets.UTF_8))) {
            return new KnownContent(reader.lines().collect(Collectors.toSet()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
