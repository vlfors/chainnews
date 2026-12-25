package dev.vlfors.chainnews.graph.internal.application.port;

import dev.vlfors.chainnews.graph.internal.application.port.ReplayProgress.ReplayTarget;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Single-writer rebuild lease, readiness transitions and page audit. Every call after {@link #acquire}
 * is fenced by the run ID: a run whose lease was taken over can no longer change readiness.
 */
public interface GraphRebuildStore {
    /**
     * READY/FAILED/REPLAYING → REBUILDING (a replaying run is superseded), or takes over an expired
     * REBUILDING lease; throws {@code GraphRebuildLeaseException} while another run is rebuilding.
     */
    UUID acquire(Instant now);

    /** Records which upstream export snapshots (and watermarks) this run projects; renews the lease. */
    void recordExports(UUID runId, Exports exports, Instant at);

    /** Audits one projected page and renews the lease; throws {@code GraphRebuildLeaseException} if lost. */
    void recordPage(UUID runId, Phase phase, int pageNumber, int itemCount, String pageFingerprint, Instant at);

    /**
     * REBUILDING → REPLAYING: exports are projected, online projection resumes and must reach
     * {@code target} before READY. Throws {@code GraphRebuildLeaseException} if the lease was lost.
     */
    void startReplay(UUID runId, int events, int relations, ReplayTarget target, Instant at);

    /** The run currently in REPLAYING, if any. */
    Optional<Replaying> replaying();

    /** REPLAYING → READY for this run only; false if a newer rebuild superseded it. */
    boolean markReady(UUID runId, Instant at);

    /** REBUILDING → FAILED for the lease holder only; a lost lease leaves the new holder untouched. */
    void fail(UUID runId, String errorCode, Instant at);

    enum Phase {
        EVENTS,
        RELATIONS,
        PATHS
    }

    record Replaying(UUID runId, ReplayTarget target, Instant since) {}

    record Exports(
            String eventsExportId,
            String eventsWatermark,
            String relationsExportId,
            String relationsWatermark,
            String pathsExportId,
            String pathsWatermark) {
        public Exports(
                String eventsExportId, String eventsWatermark, String relationsExportId, String relationsWatermark) {
            this(eventsExportId, eventsWatermark, relationsExportId, relationsWatermark, null, null);
        }
    }
}
