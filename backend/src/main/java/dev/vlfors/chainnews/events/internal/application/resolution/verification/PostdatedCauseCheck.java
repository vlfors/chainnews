package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Deterministic check that an article-claimed cause is not contradicted by an independent report (stage 6,
 * REL-26/N10). The claimed cause is known only from the article that reports the effect, while another Event of
 * the same type with a shared confirmed participant starts after the claimed cause ends, at most
 * {@link #HORIZON} later: the article names as a cause something that, by the independent report, had not yet
 * happened. Such a claim is deferred and never becomes a candidate.
 *
 * <p>A cause known only from the effect article without any contradicting report is left alone: news routinely
 * restates causes whose own report was never ingested.</p>
 */
public final class PostdatedCauseCheck {
    public static final String CAUSE_POSTDATES_CLAIM = "CAUSE_POSTDATES_CLAIM";
    /** Same window as the restated-cause lookback: a contradicting report further away is another event. */
    public static final Duration HORIZON = CandidateEventVerifier.RESTATED_CAUSE_LOOKBACK;

    private PostdatedCauseCheck() {}

    /**
     * @param cause            the claim's cause Event
     * @param causeSelfSourced true when every active mention of the cause comes from the claim's own article
     * @param sameTypeEvents   other Events of the cause's type to compare with (the cause itself is ignored)
     * @return the deferral reason, empty when the claim may be used
     */
    public static Optional<String> deferralReason(
            CanonicalEventSnapshot cause, boolean causeSelfSourced, Collection<CanonicalEventSnapshot> sameTypeEvents) {
        Objects.requireNonNull(cause, "cause must not be null");
        Objects.requireNonNull(sameTypeEvents, "sameTypeEvents must not be null");
        if (!causeSelfSourced || cause.time().interval().isEmpty()) {
            return Optional.empty();
        }
        var causeEnd = cause.time().interval().orElseThrow().endExclusive();
        var causeParticipants = confirmedParticipants(cause.identities());
        if (causeParticipants.isEmpty()) {
            return Optional.empty();
        }
        for (var other : sameTypeEvents) {
            if (other.eventId().equals(cause.eventId())
                    || other.eventType() != cause.eventType()
                    || other.time().interval().isEmpty()) {
                continue;
            }
            var otherStart = other.time().interval().orElseThrow().startInclusive();
            var shared = new HashSet<>(causeParticipants);
            shared.retainAll(confirmedParticipants(other.identities()));
            if (!shared.isEmpty()
                    && !otherStart.isBefore(causeEnd)
                    && Duration.between(causeEnd, otherStart).compareTo(HORIZON) <= 0) {
                return Optional.of(CAUSE_POSTDATES_CLAIM);
            }
        }
        return Optional.empty();
    }

    private static Set<UUID> confirmedParticipants(ConfirmedIdentityFacts identities) {
        var result = new HashSet<UUID>();
        identities.participantIdsByRole().values().forEach(result::addAll);
        result.removeAll(identities.provisionalEntityIds());
        return result;
    }
}
