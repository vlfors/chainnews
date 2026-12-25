package dev.vlfors.chainnews.events.internal.application.resolution.decision;

import dev.vlfors.chainnews.events.internal.application.resolution.EventTypeResolutionPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEvaluationStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEventEvaluation;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.MentionResolutionFacts;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome.ATTACH_EXISTING;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome.CREATE_NEW;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome.DEFER_AMBIGUOUS;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.ALL_CANDIDATES_REJECTED;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.FIRST_SEEN_INCOMPLETE;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.MULTIPLE_ADMISSIBLE_CANDIDATES;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.NO_CANDIDATES;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.NO_ADMISSIBLE_CANDIDATE_PROVISIONAL;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.SINGLE_ADMISSIBLE_CANDIDATE;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.ACTIVE_CONCURRENT_BACKLOG;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.MISSING_REQUIRED_IDENTITIES;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.UNSUPPORTED_EVENT_TYPE;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.UNRESOLVED_CANDIDATE;

/**
 * MVP ambiguity policy applied after every candidate has been verified.
 *
 * <p>The policy is pure and thread-safe. Technical failures must be handled
 * before calling it and must never be converted into {@code CREATE_NEW}.</p>
 */
public final class ResolutionDecisionPolicy {

    public static final String VERSION = "event-resolution-policy-v8";

    private final EventTypeResolutionPolicy eventTypePolicy;

    public ResolutionDecisionPolicy() {
        this(new EventTypeResolutionPolicy());
    }

    ResolutionDecisionPolicy(EventTypeResolutionPolicy eventTypePolicy) {
        this.eventTypePolicy = Objects.requireNonNull(eventTypePolicy, "eventTypePolicy must not be null");
    }

    public EventResolutionDecision decide(
            MentionResolutionFacts sourceMention,
            Collection<CandidateEventEvaluation> candidateEvaluations,
            boolean hasActiveConcurrentBacklog) {
        Objects.requireNonNull(sourceMention, "sourceMention must not be null");
        var candidates = immutableCandidates(candidateEvaluations);
        if (sourceMention.unresolvedClassification()) {
            if (!groundedUnknown(sourceMention)) {
                return decision(DEFER_AMBIGUOUS, null, ResolutionDecisionReason.UNKNOWN_CLASSIFICATION_UNGROUNDED);
            }
            if (hasActiveConcurrentBacklog) {
                return decision(DEFER_AMBIGUOUS, null, ACTIVE_CONCURRENT_BACKLOG);
            }
            if (candidates.isEmpty()
                    || candidates.stream()
                            .allMatch(candidate -> candidate.status() == CandidateEvaluationStatus.REJECTED)) {
                return decision(CREATE_NEW, null, ResolutionDecisionReason.FIRST_SEEN_UNKNOWN_CLASSIFICATION);
            }
            var admissible = candidates.stream()
                    .filter(candidate -> candidate.status() == CandidateEvaluationStatus.ADMISSIBLE)
                    .toList();
            if (admissible.size() == 1
                    && candidates.stream()
                            .allMatch(candidate -> candidate.status() == CandidateEvaluationStatus.REJECTED
                                    || candidate.status() == CandidateEvaluationStatus.ADMISSIBLE)) {
                return decision(ATTACH_EXISTING, admissible.getFirst().eventId(), SINGLE_ADMISSIBLE_CANDIDATE);
            }
            return decision(DEFER_AMBIGUOUS, null, UNRESOLVED_CANDIDATE);
        }
        if (!eventTypePolicy.supports(sourceMention.eventType())) {
            return decision(DEFER_AMBIGUOUS, null, UNSUPPORTED_EVENT_TYPE);
        }
        if (!hasRequiredIdentities(sourceMention)) {
            return decision(DEFER_AMBIGUOUS, null, MISSING_REQUIRED_IDENTITIES);
        }
        if (hasActiveConcurrentBacklog) {
            return decision(DEFER_AMBIGUOUS, null, ACTIVE_CONCURRENT_BACKLOG);
        }
        if (candidates.isEmpty()) {
            return decision(CREATE_NEW, null, NO_CANDIDATES);
        }

        var admissible = candidates.stream()
                .filter(candidate -> candidate.status() == CandidateEvaluationStatus.ADMISSIBLE)
                .toList();
        var allRejected =
                candidates.stream().allMatch(candidate -> candidate.status() == CandidateEvaluationStatus.REJECTED);
        if (allRejected) {
            return decision(CREATE_NEW, null, ALL_CANDIDATES_REJECTED);
        }
        if (admissible.size() > 1) {
            return decision(DEFER_AMBIGUOUS, null, MULTIPLE_ADMISSIBLE_CANDIDATES);
        }
        var allOthersRejected = candidates.stream()
                .allMatch(candidate -> candidate.status() == CandidateEvaluationStatus.REJECTED
                        || candidate.status() == CandidateEvaluationStatus.ADMISSIBLE);
        if (admissible.size() == 1 && allOthersRejected) {
            return decision(ATTACH_EXISTING, admissible.getFirst().eventId(), SINGLE_ADMISSIBLE_CANDIDATE);
        }
        var noAdmissibleCandidateCanBeTrusted = admissible.isEmpty()
                && candidates.stream()
                        .anyMatch(candidate -> candidate.status() == CandidateEvaluationStatus.UNKNOWN
                                || candidate.status() == CandidateEvaluationStatus.INCONSISTENT);
        if (noAdmissibleCandidateCanBeTrusted) {
            return decision(CREATE_NEW, null, NO_ADMISSIBLE_CANDIDATE_PROVISIONAL);
        }
        return decision(DEFER_AMBIGUOUS, null, UNRESOLVED_CANDIDATE);
    }

    /**
     * Completes the retrieval pass used for a mention whose required identities are incomplete.
     * An empty or hard-rejected snapshot means only that there is no existing Event that can retain
     * the observation. The first observation therefore starts a provisional Event. A possibly matching
     * Event keeps the mention unresolved instead of creating an unsafe duplicate.
     */
    public EventResolutionDecision decideIncompleteIdentityAfterRetrieval(
            MentionResolutionFacts sourceMention,
            Collection<CandidateEventEvaluation> candidateEvaluations,
            boolean hasActiveConcurrentBacklog) {
        Objects.requireNonNull(sourceMention, "sourceMention must not be null");
        var candidates = immutableCandidates(candidateEvaluations);
        if (!eventTypePolicy.supports(sourceMention.eventType())) {
            return decision(DEFER_AMBIGUOUS, null, UNSUPPORTED_EVENT_TYPE);
        }
        if (hasActiveConcurrentBacklog) {
            return decision(DEFER_AMBIGUOUS, null, ACTIVE_CONCURRENT_BACKLOG);
        }
        if (candidates.isEmpty()
                || candidates.stream()
                        .allMatch(candidate -> candidate.status() == CandidateEvaluationStatus.REJECTED)) {
            return decision(CREATE_NEW, null, FIRST_SEEN_INCOMPLETE);
        }
        var admissible = candidates.stream()
                .filter(candidate -> candidate.status() == CandidateEvaluationStatus.ADMISSIBLE)
                .toList();
        var onlyOneAdmissible = admissible.size() == 1
                && candidates.stream()
                        .allMatch(candidate -> candidate.status() == CandidateEvaluationStatus.REJECTED
                                || candidate.status() == CandidateEvaluationStatus.ADMISSIBLE);
        // A recovered causal endpoint may legitimately omit a role that the clause does not name.
        // The verifier has already required grounded content, compatible type/lifecycle, a participant
        // anchor and strong semantic identity. Promote only the unique admissible restatement; two
        // similar Events remain versioned ambiguity and article/retrieval order never decides.
        if (sourceMention.restatedCause() && onlyOneAdmissible) {
            return decision(ATTACH_EXISTING, admissible.getFirst().eventId(), SINGLE_ADMISSIBLE_CANDIDATE);
        }
        return decision(DEFER_AMBIGUOUS, null, MISSING_REQUIRED_IDENTITIES);
    }

    private boolean hasRequiredIdentities(MentionResolutionFacts source) {
        return eventTypePolicy.hasRequiredIdentities(source.eventType(), source.identities());
    }

    private static boolean groundedUnknown(MentionResolutionFacts source) {
        return source.contentGrounded()
                || source.time().interval().isPresent()
                || !source.identities().participantIdsByRole().isEmpty()
                || !source.identities().locationIds().isEmpty();
    }

    private static List<CandidateEventEvaluation> immutableCandidates(
            Collection<CandidateEventEvaluation> evaluations) {
        Objects.requireNonNull(evaluations, "candidateEvaluations must not be null");
        var copy = List.copyOf(evaluations);
        var eventIds = new HashSet<UUID>();
        for (var evaluation : copy) {
            Objects.requireNonNull(evaluation, "candidateEvaluations must not contain null");
            if (!eventIds.add(evaluation.eventId())) {
                throw new IllegalArgumentException("candidateEvaluations must contain unique event IDs");
            }
        }
        return copy;
    }

    private static EventResolutionDecision decision(
            EventResolutionOutcome outcome, UUID eventId, ResolutionDecisionReason reason) {
        return new EventResolutionDecision(outcome, Optional.ofNullable(eventId), reason, VERSION);
    }
}
