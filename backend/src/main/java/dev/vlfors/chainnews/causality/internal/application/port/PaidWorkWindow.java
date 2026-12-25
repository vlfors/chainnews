package dev.vlfors.chainnews.causality.internal.application.port;

import java.util.UUID;

/** Read-only paid-run availability used by schedulers before they claim provider work. */
@FunctionalInterface
public interface PaidWorkWindow {
    State current();

    static PaidWorkWindow unrestricted() {
        return () -> State.unrestricted();
    }

    record State(boolean enforced, UUID runId, String unavailableReason) {
        public State {
            if (enforced && runId == null && (unavailableReason == null || unavailableReason.isBlank())) {
                throw new IllegalArgumentException("an unavailable paid window requires a reason");
            }
            if (runId != null && unavailableReason != null) {
                throw new IllegalArgumentException("an active paid window cannot have an unavailable reason");
            }
        }

        public static State unrestricted() {
            return new State(false, null, null);
        }

        public static State active(UUID runId) {
            if (runId == null) throw new IllegalArgumentException("runId must not be null");
            return new State(true, runId, null);
        }

        public static State unavailable(String reason) {
            return new State(true, null, reason);
        }

        public boolean available() {
            return !enforced || runId != null;
        }
    }
}
