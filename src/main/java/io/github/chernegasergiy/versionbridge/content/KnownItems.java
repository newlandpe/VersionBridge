package io.github.chernegasergiy.versionbridge.content;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Item runtime IDs advertised by a Bedrock protocol's item palette. */
public final class KnownItems {
    private static final int[] TABLES = {
            475, 486, 503,
            527, 534, 544, 545, 554, 557, 560, 567, 568, 575, 582, 589, 594, 618, 622, 630, 649, 662, 671,
            685, 686, 712, 729, 748, 766, 776, 786, 800, 818, 819, 827, 843, 844, 859, 860, 898,
            924, 944, 975, 1001, 2168, 2169, 2193, 2225, 2259
    };
    private final Map<String, Integer> ids;

    private KnownItems(Map<String, Integer> ids) {
        this.ids = ids;
    }

    public Integer runtimeId(String identifier) {
        return ids.get(identifier);
    }

    /** Returns null when no exact runtime-ID palette is bundled for the protocol. */
    public static KnownItems load(int protocol) {
        int selected = -1;
        for (int table : TABLES) {
            if (table <= protocol) selected = table;
        }
        if (selected < 0) return null;
        InputStream resource = KnownItems.class.getResourceAsStream(
                "/content/item-runtime-ids/" + selected + ".txt.gz");
        if (resource == null) return null;
        Map<String, Integer> ids = new HashMap<>();
        try (var reader = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(resource), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int tab = line.lastIndexOf('\t');
                if (tab > 0) ids.put(line.substring(0, tab), Integer.parseInt(line.substring(tab + 1)));
            }
            return new KnownItems(Map.copyOf(ids));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
