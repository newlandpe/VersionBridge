package io.github.chernegasergiy.versionbridge.core;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.step.BlockRemapStep;
import io.github.chernegasergiy.versionbridge.step.CodecOnlyStep;
import io.github.chernegasergiy.versionbridge.step.ContentRemapStep;
import io.github.chernegasergiy.versionbridge.step.V527ToV534;
import io.github.chernegasergiy.versionbridge.step.V671ToV2225;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Єдине місце, де перелічено підтримувані версії. */
public final class Versions {
    public static final int SERVER_1_26_60 = 2225;

    public static StepRegistry defaults() {
        StepRegistry registry = new StepRegistry();
        registry.register(527, 534, V527ToV534::new);
        // 1.19.10 … 1.20.80. 567 і 568 — це 1.19.60/62 та 1.19.63.
        int[] legacy = {534, 544, 545, 554, 557, 560, 567, 568, 575, 582,
                589, 594, 618, 622, 630, 649, 662, 671};
        for (int i = 0; i + 1 < legacy.length; i++) {
            registry.register(legacy[i], legacy[i + 1], CodecOnlyStep::new);
        }
        return registry.register(671, SERVER_1_26_60, V671ToV2225::new);
    }

    /** Повний набір кроків від клієнта до сервера. */
    public static Optional<List<ProtocolStep>> steps(int client, int server) {
        return defaults().path(client, server).map(path -> {
            List<ProtocolStep> steps = new ArrayList<>();
            steps.add(new BlockRemapStep());
            steps.add(new ContentRemapStep());
            steps.addAll(path);
            return steps;
        });
    }

    private Versions() {
    }
}
