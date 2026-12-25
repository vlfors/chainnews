package dev.vlfors.chainnews.candidates.internal.application.port;

import java.util.List;
import java.util.UUID;

public interface CandidateDirtyTargetStore {
    List<DirtyTarget> claim(int limit);

    void processed(UUID targetEventId, long capturedRevision, long configGeneration, String configFingerprint);

    void failed(UUID targetEventId, long capturedRevision, String errorCode);

    void release(UUID targetEventId, long capturedRevision);

    void sweepUnapplied(String configFingerprint, int batchSize);

    /** Stops a permanent or exhausted failure. The target is no longer dirty; {@code last_error_code} explains it. */
    void terminal(UUID targetEventId, long capturedRevision, String errorCode);

    /** Makes a terminal target runnable again after the cause has been fixed. */
    boolean redrive(UUID targetEventId);

    record DirtyTarget(UUID targetEventId, long dirtyRevision, int attemptCount) {
        public DirtyTarget(UUID targetEventId, long dirtyRevision) {
            this(targetEventId, dirtyRevision, 0);
        }
    }
}
