package dev.vlfors.chainnews.candidates.internal.application.port;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Projection of Event-level article relation claims; a second source of candidate pairs. */
public interface CandidateClaimLinkStore {

    /** Applies one link version idempotently and marks the effect Event dirty when it changed. */
    Outcome apply(UUID messageId, ClaimLink link);

    /**
     * Active links whose effect is the target: EXPLICIT always, IMPLIED only when {@code includeImplied};
     * EXPLICIT first, then most publishers, then by cause id.
     */
    List<ClaimSource> claimCauses(UUID targetEventId, boolean includeImplied);

    enum Outcome {
        APPLIED,
        STALE,
        DUPLICATE
    }

    record ClaimLink(
            UUID linkId,
            UUID causeEventId,
            UUID effectEventId,
            long version,
            boolean active,
            String strongestKind,
            int publisherCount,
            String linkFingerprint) {
        public ClaimLink {
            Objects.requireNonNull(linkId, "linkId must not be null");
            Objects.requireNonNull(causeEventId, "causeEventId must not be null");
            Objects.requireNonNull(effectEventId, "effectEventId must not be null");
            Objects.requireNonNull(linkFingerprint, "linkFingerprint must not be null");
            if (causeEventId.equals(effectEventId)
                    || version <= 0
                    || publisherCount < 0
                    || active == (strongestKind == null)) {
                throw new IllegalArgumentException("invalid claim link");
            }
        }
    }

    record ClaimSource(UUID sourceEventId, String linkFingerprint, int publisherCount, String kind) {
        public static final String EXPLICIT = "EXPLICIT";
        public static final String IMPLIED = "IMPLIED";

        public ClaimSource {
            Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
            Objects.requireNonNull(linkFingerprint, "linkFingerprint must not be null");
            if (!EXPLICIT.equals(kind) && !IMPLIED.equals(kind)) {
                throw new IllegalArgumentException("claim source kind must be EXPLICIT or IMPLIED");
            }
        }

        public ClaimSource(UUID sourceEventId, String linkFingerprint, int publisherCount) {
            this(sourceEventId, linkFingerprint, publisherCount, EXPLICIT);
        }

        public boolean implied() {
            return IMPLIED.equals(kind);
        }
    }
}
