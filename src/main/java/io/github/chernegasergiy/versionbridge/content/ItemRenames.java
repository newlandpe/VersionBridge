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

/** Names under which an older client knows items that the server has since renamed or split. */
public final class ItemRenames {
    private static final int ANY_META = -1;
    public static final ItemRenames NONE = new ItemRenames(Map.of(), Map.of());

    /** @param meta legacy meta value, or -1 for a plain rename */
    public record Alias(String name, int meta) {
        public int applyTo(int original) {
            return meta == ANY_META ? original : meta;
        }
    }

    private final Map<String, Alias> toClient;
    private final Map<Alias, String> toServer;

    private ItemRenames(Map<String, Alias> toClient, Map<Alias, String> toServer) {
        this.toClient = toClient;
        this.toServer = toServer;
    }

    public Alias toClient(String serverName) {
        return toClient.get(serverName);
    }

    /** @return the server name of a split item with this legacy meta, or null */
    public String splitToServer(String clientName, int meta) {
        return meta == ANY_META ? null : toServer.get(new Alias(clientName, meta));
    }

    /** @return the server name of a plainly renamed item, or null */
    public String renamedToServer(String clientName) {
        return toServer.get(new Alias(clientName, ANY_META));
    }

    public static ItemRenames load(int protocol) {
        int best = -1;
        for (int table : KnownContent.tables()) {
            if (table <= protocol) best = table;
        }
        InputStream resource = ItemRenames.class.getResourceAsStream("/content/item-renames/" + best + ".txt.gz");
        if (resource == null) return NONE;
        Map<String, Alias> toClient = new HashMap<>();
        Map<Alias, String> toServer = new HashMap<>();
        try (var reader = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(resource), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.split("\t");
                Alias alias = new Alias(parts[1], Integer.parseInt(parts[2]));
                // The first line of a server name is its canonical legacy form.
                toClient.putIfAbsent(parts[0], alias);
                toServer.put(alias, parts[0]);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new ItemRenames(toClient, toServer);
    }
}
