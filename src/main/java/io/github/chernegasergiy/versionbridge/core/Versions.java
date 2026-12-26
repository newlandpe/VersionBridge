package io.github.chernegasergiy.versionbridge.core;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.step.BlockRemapStep;
import io.github.chernegasergiy.versionbridge.step.CodecOnlyStep;
import io.github.chernegasergiy.versionbridge.step.ContentRemapStep;
import io.github.chernegasergiy.versionbridge.step.PacketNormalizer;
import io.github.chernegasergiy.versionbridge.step.V1001ToV2168;
import io.github.chernegasergiy.versionbridge.step.V2225ToV2259;
import io.github.chernegasergiy.versionbridge.step.V527ToV534;
import io.github.chernegasergiy.versionbridge.step.V766ToV776;
import io.github.chernegasergiy.versionbridge.step.V786ToV800;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The single place where supported versions are listed. */
public final class Versions {
    public static final int SERVER_1_26_70 = 2259;

    public static StepRegistry defaults() {
        StepRegistry registry = new StepRegistry();
        registry.register(475, 486, CodecOnlyStep::new);
        registry.register(486, 503, CodecOnlyStep::new);
        registry.register(503, 527, CodecOnlyStep::new);
        registry.register(527, 534, V527ToV534::new);
        // 1.19.10 … 1.21.50
        int[] to766 = {534, 544, 545, 554, 557, 560, 567, 568, 575, 582,
                589, 594, 618, 622, 630, 649, 662, 671,
                685, 686, 712, 729, 748, 766};
        for (int i = 0; i + 1 < to766.length; i++) {
            registry.register(to766[i], to766[i + 1], CodecOnlyStep::new);
        }
        registry.register(766, 776, V766ToV776::new);
        registry.register(776, 786, CodecOnlyStep::new);
        registry.register(786, 800, V786ToV800::new);
        // 1.21.80 … 1.26.30
        int[] to1001 = {800, 818, 819, 827, 843, 844, 859, 860, 898, 924, 944, 975, 1001};
        for (int i = 0; i + 1 < to1001.length; i++) {
            registry.register(to1001[i], to1001[i + 1], CodecOnlyStep::new);
        }
        registry.register(1001, 2168, V1001ToV2168::new);
        // 1.26.40 … 1.26.60
        int[] to2225 = {2168, 2169, 2193, 2225};
        for (int i = 0; i + 1 < to2225.length; i++) {
            registry.register(to2225[i], to2225[i + 1], CodecOnlyStep::new);
        }
        return registry.register(2225, SERVER_1_26_70, V2225ToV2259::new);
    }

    /** The complete set of steps from client to server. */
    public static Optional<List<ProtocolStep>> steps(int client, int server) {
        return defaults().path(client, server).map(path -> {
            List<ProtocolStep> steps = new ArrayList<>();
            steps.add(new BlockRemapStep());
            steps.add(new ContentRemapStep());
            steps.add(new PacketNormalizer());
            steps.addAll(path);
            return steps;
        });
    }

    private Versions() {
    }
}
