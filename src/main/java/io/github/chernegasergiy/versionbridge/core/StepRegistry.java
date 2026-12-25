package io.github.chernegasergiy.versionbridge.core;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import java.util.*;
import java.util.function.Supplier;

/** Version chain: each older version points to the next newer version. */
public final class StepRegistry {
    private record Link(int newer, Supplier<ProtocolStep> factory) {
    }

    private final Map<Integer, Link> links = new HashMap<>();

    public StepRegistry register(int older, int newer, Supplier<ProtocolStep> factory) {
        if (older >= newer) {
            throw new IllegalArgumentException("older >= newer: " + older + " -> " + newer);
        }
        if (links.putIfAbsent(older, new Link(newer, factory)) != null) {
            throw new IllegalStateException("Step already registered for " + older);
        }
        return this;
    }

    /** Steps ordered from client to server, or empty if no path exists. */
    public Optional<List<ProtocolStep>> path(int client, int server) {
        List<ProtocolStep> steps = new ArrayList<>();
        for (int version = client; version != server; ) {
            Link link = links.get(version);
            if (link == null || link.newer() > server) {
                return Optional.empty();
            }
            steps.add(link.factory().get());
            version = link.newer();
        }
        return Optional.of(steps);
    }
}
