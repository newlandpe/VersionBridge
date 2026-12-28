package io.github.chernegasergiy.versionbridge.core;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/** Logs each warning once per connection. */
final class WarningLog {
    private final Set<String> seen = new HashSet<>();
    private final Consumer<String> logger;

    WarningLog(Consumer<String> logger) {
        this.logger = logger;
    }

    void once(String message) {
        once(message, message);
    }

    /** For messages with variable details: only the first one with a given key is logged. */
    void once(String key, String message) {
        if (seen.add(key)) {
            logger.accept(message);
        }
    }
}
