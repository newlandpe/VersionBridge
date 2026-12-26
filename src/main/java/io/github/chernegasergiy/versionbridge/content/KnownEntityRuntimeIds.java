package io.github.chernegasergiy.versionbridge.content;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Entity runtime IDs used by each Bedrock protocol palette. */
public final class KnownEntityRuntimeIds {
    private final Map<String, Integer> ids;

    private KnownEntityRuntimeIds(Map<String, Integer> ids) {
        this.ids = ids;
    }

    public Integer runtimeId(String identifier) {
        return ids.get(identifier);
    }

    public static KnownEntityRuntimeIds load(int protocol) {
        int best = -1;
        for (int table : new int[]{475, 486, 503, 527,534,544,545,554,557,560,567,568,575,582,589,594,618,622,630,649,662,671,
                685,686,712,729,748,766,776,786,800,818,819,827,843,844,859,860,898,924,944,975,1001,
                2168,2169,2193,2225,2259}) {
            if (table <= protocol) best = table;
        }
        if (best < 0) return null;
        InputStream resource = KnownEntityRuntimeIds.class.getResourceAsStream(
                "/content/entity-runtime-ids/" + best + ".txt.gz");
        if (resource == null) return null;
        Map<String, Integer> ids = new HashMap<>();
        try (var reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(resource), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int separator = line.lastIndexOf('\t');
                if (separator > 0) ids.put(line.substring(0, separator), Integer.parseInt(line.substring(separator + 1)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new KnownEntityRuntimeIds(ids);
    }
}
