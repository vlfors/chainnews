package dev.vlfors.chainnews.events.internal.application.resolution.write;

import dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionDecision;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateRetrievalSnapshot;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEvaluationStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEventEvaluation;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.MentionResolutionFacts;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Complete immutable input for one atomic resolution persistence attempt. */
public record EventResolutionWriteCommand(
        UUID requestedDecisionId,
        UUID mentionId,
        String processingVersion,
        MentionResolutionFacts sourceFacts,
        Optional<CandidateRetrievalSnapshot> candidateSnapshot,
        List<CandidateEventEvaluation> evaluations,
        boolean activeConcurrentBacklog,
        EventResolutionDecision decision,
        Optional<CanonicalEventDraft> newEvent,
        UUID correlationId,
        UUID causationId) {

    public EventResolutionWriteCommand {
        Objects.requireNonNull(requestedDecisionId, "requestedDecisionId must not be null");
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        processingVersion = requireText(processingVersion);
        Objects.requireNonNull(sourceFacts, "sourceFacts must not be null");
        candidateSnapshot = Objects.requireNonNull(candidateSnapshot, "candidateSnapshot must not be null");
        evaluations = List.copyOf(Objects.requireNonNull(evaluations, "evaluations must not be null"));
        Objects.requireNonNull(decision, "decision must not be null");
        newEvent = Objects.requireNonNull(newEvent, "newEvent must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        validateSnapshot(mentionId, sourceFacts, candidateSnapshot);
        validateEvaluations(evaluations);
        validateOutcome(sourceFacts, candidateSnapshot, evaluations, decision, newEvent);
    }

    public EventResolutionWriteCommand(
            UUID requestedDecisionId,
            UUID mentionId,
            String processingVersion,
            MentionResolutionFacts sourceFacts,
            Optional<CandidateRetrievalSnapshot> candidateSnapshot,
            List<CandidateEventEvaluation> evaluations,
            boolean activeConcurrentBacklog,
            EventResolutionDecision decision,
            Optional<CanonicalEventDraft> newEvent) {
        this(
                requestedDecisionId,
                mentionId,
                processingVersion,
                sourceFacts,
                candidateSnapshot,
                evaluations,
                activeConcurrentBacklog,
                decision,
                newEvent,
                requestedDecisionId,
                requestedDecisionId);
    }

    public long expectedMembershipVersion() {
        var selectedEventId = decision.selectedEventId()
                .orElseThrow(() -> new IllegalStateException("expectedMembershipVersion is only available for attach"));
        return evaluations.stream()
                .filter(evaluation -> evaluation.eventId().equals(selectedEventId))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("selected Event evaluation is missing"))
                .eventMembershipVersion();
    }

    private static void validateSnapshot(
            UUID mentionId, MentionResolutionFacts sourceFacts, Optional<CandidateRetrievalSnapshot> snapshot) {
        snapshot.ifPresent(value -> {
            if (!value.sourceIdentity().mentionId().equals(mentionId)) {
                throw new IllegalArgumentException("candidate snapshot must belong to mentionId");
            }
            if (value.sourceEventType() != sourceFacts.eventType()) {
                throw new IllegalArgumentException("candidate snapshot EventType must match source facts");
            }
            if (!value.rawTypeLabel().equals(sourceFacts.rawTypeLabel())
                    || !value.classificationState().equals(sourceFacts.classificationState())
                    || value.classificationVersion() != sourceFacts.classificationVersion()) {
                throw new IllegalArgumentException("candidate snapshot classification must match source facts");
            }
        });
    }

    private static void validateEvaluations(List<CandidateEventEvaluation> evaluations) {
        var eventIds = new HashSet<UUID>();
        for (var evaluation : evaluations) {
            Objects.requireNonNull(evaluation, "evaluations must not contain null");
            if (!eventIds.add(evaluation.eventId())) {
                throw new IllegalArgumentException("evaluations must contain unique Event IDs");
            }
        }
    }

    private static void validateOutcome(
            MentionResolutionFacts sourceFacts,
            Optional<CandidateRetrievalSnapshot> candidateSnapshot,
            List<CandidateEventEvaluation> evaluations,
            EventResolutionDecision decision,
            Optional<CanonicalEventDraft> newEvent) {
        if (decision.outcome() == EventResolutionOutcome.CREATE_NEW) {
            if (candidateSnapshot.isEmpty()) {
                throw new IllegalArgumentException("CREATE_NEW requires a candidate retrieval snapshot");
            }
            var draft = newEvent.orElseThrow(
                    () -> new IllegalArgumentException("CREATE_NEW requires a canonical Event draft"));
            if (draft.eventType() != sourceFacts.eventType()) {
                throw new IllegalArgumentException("new Event type must match source facts");
            }
            if (!draft.rawTypeLabel().equals(sourceFacts.rawTypeLabel())
                    || !draft.classificationState().equals(sourceFacts.classificationState())
                    || draft.classificationVersion() != sourceFacts.classificationVersion()) {
                throw new IllegalArgumentException("new Event classification must match source facts");
            }
            if (!draft.time().equals(sourceFacts.time()) || !draft.identities().equals(sourceFacts.identities())) {
                throw new IllegalArgumentException("new Event constraints must match source facts");
            }
            validateEvaluationCandidates(candidateSnapshot.orElseThrow(), evaluations);
            return;
        }
        if (newEvent.isPresent()) {
            throw new IllegalArgumentException(decision.outcome() + " must not contain a new Event draft");
        }
        if (decision.outcome() == EventResolutionOutcome.ATTACH_EXISTING) {
            var snapshot = candidateSnapshot.orElseThrow(
                    () -> new IllegalArgumentException("ATTACH_EXISTING requires a candidate retrieval snapshot"));
            var selectedId = decision.selectedEventId().orElseThrow();
            var selected = evaluations.stream()
                    .filter(evaluation -> evaluation.eventId().equals(selectedId))
                    .findFirst()
                    .orElseThrow(
                            () -> new IllegalArgumentException("ATTACH_EXISTING requires selected Event evaluation"));
            if (selected.status() != CandidateEvaluationStatus.ADMISSIBLE) {
                throw new IllegalArgumentException("selected Event evaluation must be ADMISSIBLE");
            }
            validateEvaluationCandidates(snapshot, evaluations);
            var selectedCandidate = snapshot.candidateEvents().stream()
                    .filter(candidate -> candidate.eventId().equals(selectedId))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("selected Event must exist in candidate snapshot"));
            if (selectedCandidate.eventMembershipVersion() != selected.eventMembershipVersion()) {
                throw new IllegalArgumentException("selected evaluation version must match candidate snapshot");
            }
        } else if (candidateSnapshot.isPresent()) {
            validateEvaluationCandidates(candidateSnapshot.orElseThrow(), evaluations);
        }
    }

    private static void validateEvaluationCandidates(
            CandidateRetrievalSnapshot snapshot, List<CandidateEventEvaluation> evaluations) {
        var candidateIds = new HashSet<UUID>();
        snapshot.candidateEvents().forEach(candidate -> candidateIds.add(candidate.eventId()));
        for (var evaluation : evaluations) {
            if (!candidateIds.contains(evaluation.eventId())) {
                throw new IllegalArgumentException("every evaluation must belong to the candidate snapshot");
            }
        }
    }

    private static String requireText(String value) {
        Objects.requireNonNull(value, "processingVersion must not be null");
        var normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("processingVersion must not be blank");
        }
        return normalized;
    }
}
