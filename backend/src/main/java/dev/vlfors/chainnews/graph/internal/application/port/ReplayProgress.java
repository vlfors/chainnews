package dev.vlfors.chainnews.graph.internal.application.port;

import java.util.Map;

/**
 * Position of the online projector in its input streams. A rebuild captures the target after the
 * exports are projected; readiness returns to READY once the projector has consumed up to it.
 */
public interface ReplayProgress {
    /** Current end positions of every online input partition. */
    ReplayTarget capture();

    /** Messages the online projector still has to consume to reach {@code target}; 0 when caught up. */
    long remaining(ReplayTarget target);

    /** Opaque partition key → position; an empty target is reached immediately. */
    record ReplayTarget(Map<String, Long> positions) {
        public ReplayTarget {
            positions = Map.copyOf(positions);
        }
    }
}
