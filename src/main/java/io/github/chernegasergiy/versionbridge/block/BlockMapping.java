package io.github.chernegasergiy.versionbridge.block;

import java.io.*;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

/** Mapping from "server block hash -> client ID" and back. */
public final class BlockMapping {
    private static final int[] TABLES = {
            475, 486, 503,
            527, 534, 544, 554, 557, 560, 567, 575, 582, 589, 594, 618, 622, 630, 649, 662, 671,
            685, 712, 729, 748, 766, 776, 786, 800, 818, 819, 844, 859, 898,
            924, 944, 975, 1001, 2168, 2193, 2225
    };
    private static final Map<Integer, BlockMapping> CACHE = new ConcurrentHashMap<>();

    private final Map<Integer, Integer> toClient = new HashMap<>();
    private final Map<Integer, Integer> toServer = new HashMap<>();
    private final int fallback;

    /** The closest table not newer than the client (hotfixes have no separate palettes). */
    public static BlockMapping forProtocol(int protocol) {
        int best = TABLES[0];
        for (int table : TABLES) {
            if (table <= protocol) best = table;
        }
        return CACHE.computeIfAbsent(best, BlockMapping::new);
    }

    private BlockMapping(int protocol) {
        String path = "/blocks/" + protocol + ".bin.gz";
        InputStream resource = BlockMapping.class.getResourceAsStream(path);
        if (resource == null) {
            throw new IllegalStateException("Missing block table " + path);
        }
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(resource)))) {
            fallback = in.readInt();
            // Read in insertion order: exact matches first, then fallbacks for new server states.
            Map<Integer, Integer> pairs = new LinkedHashMap<>();
            for (int i = in.readInt(); i > 0; i--) {
                pairs.put(in.readInt(), in.readInt());
            }
            pairs.forEach((server, client) -> {
                toClient.put(server, client);
                toServer.putIfAbsent(client, server);
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public boolean knows(int serverHash) {
        return toClient.containsKey(serverHash);
    }

    public int toClient(int serverHash) {
        return toClient.getOrDefault(serverHash, fallback);
    }

    public int toServer(int clientId) {
        return toServer.getOrDefault(clientId, clientId);
    }
}
