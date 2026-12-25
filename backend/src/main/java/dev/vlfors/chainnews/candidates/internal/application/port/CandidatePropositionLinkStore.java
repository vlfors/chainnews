package dev.vlfors.chainnews.candidates.internal.application.port;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Projection of positive semantic propositions. One quota, no lexical kind. */
public interface CandidatePropositionLinkStore {
    Outcome apply(UUID messageId, PropositionLink link);

    List<PropositionSource> positiveCauses(UUID targetEventId);

    enum Outcome {
        APPLIED,
        STALE,
        DUPLICATE
    }

    record PropositionLink(
            UUID linkId,
            UUID causeEventId,
            UUID effectEventId,
            long version,
            boolean active,
            int positiveCount,
            String linkFingerprint) {
        public PropositionLink {
            Objects.requireNonNull(linkId, "linkId must not be null");
            Objects.requireNonNull(causeEventId, "causeEventId must not be null");
            Objects.requireNonNull(effectEventId, "effectEventId must not be null");
            Objects.requireNonNull(linkFingerprint, "linkFingerprint must not be null");
            if (causeEventId.equals(effectEventId)
                    || version <= 0
                    || positiveCount < 0
                    || active == (positiveCount == 0)) {
                throw new IllegalArgumentException("invalid proposition link");
            }
        }
    }

    record PropositionSource(UUID sourceEventId, String linkFingerprint, int positiveCount) {
        public PropositionSource {
            Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
            Objects.requireNonNull(linkFingerprint, "linkFingerprint must not be null");
            if (positiveCount <= 0) throw new IllegalArgumentException("a source proposition is positive");
        }
    }
}
