package dev.vlfors.chainnews.candidates.internal.application.port;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Projection of a proposition whose one side is not yet a canonical Event. */
public interface CandidatePendingPropositionStore {
    Outcome apply(UUID messageId, PendingBinding binding);

    /** Event pairs whose explicit proposition is already owned by the open endpoint lifecycle. */
    List<UUID> openOwnedCausesOf(UUID targetEventId);

    enum Outcome {
        APPLIED,
        STALE,
        DUPLICATE
    }

    record PendingBinding(
            UUID bindingId,
            UUID propositionId,
            String status,
            UUID resolvedEventId,
            UUID unresolvedMentionId,
            String unresolvedSide,
            List<UUID> admissibleEventIds,
            String fingerprint,
            long version) {
        public PendingBinding {
            Objects.requireNonNull(bindingId, "bindingId must not be null");
            Objects.requireNonNull(propositionId, "propositionId must not be null");
            Objects.requireNonNull(resolvedEventId, "resolvedEventId must not be null");
            Objects.requireNonNull(unresolvedMentionId, "unresolvedMentionId must not be null");
            Objects.requireNonNull(fingerprint, "fingerprint must not be null");
            admissibleEventIds = List.copyOf(admissibleEventIds);
            if (version <= 0) throw new IllegalArgumentException("version must be positive");
        }

        public boolean active() {
            return "PENDING_CAUSE_BINDING".equals(status) || "PENDING_EFFECT_BINDING".equals(status);
        }
    }
}
