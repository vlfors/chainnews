package dev.vlfors.chainnews.events.internal.application.resolution.decision;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.resolution.time.CanonicalTimeInterval;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEvaluationStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEventEvaluation;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventLifecycleStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.MentionResolutionFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionCheck;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.UNRESOLVED_CANDIDATE;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.FIRST_SEEN_UNKNOWN_CLASSIFICATION;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason.UNKNOWN_CLASSIFICATION_UNGROUNDED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEvaluationStatus.ADMISSIBLE;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEvaluationStatus.INCONSISTENT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEvaluationStatus.REJECTED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEvaluationStatus.UNKNOWN;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LIFECYCLE_COMPATIBLE;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_NOT_REQUIRED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_CONFLICT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_OVERLAP;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TYPE_CONFLICT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TYPE_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_UNKNOWN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResolutionDecisionPolicyTest {

    private final ResolutionDecisionPolicy policy = new ResolutionDecisionPolicy();

    @Test
    void createsWhenThereAreNoCandidates() {
        var decision = policy.decide(eligibleMention(), List.of(), false);

        assertThat(decision.outcome()).isEqualTo(CREATE_NEW);
        assertThat(decision.reason()).isEqualTo(NO_CANDIDATES);
        assertThat(decision.selectedEventId()).isEmpty();
    }

    @Test
    void groundedOpenTypeCreatesAProvisionalEventWithoutInventingAnEnum() {
        var mention = new MentionResolutionFacts(
                null,
                eligibleMention().time(),
                eligibleMention().identities(),
                EventLifecycleStatus.OCCURRED,
                false,
                "NET_OUTFLOW",
                "UNCLASSIFIED",
                1);

        var decision = policy.decide(mention, List.of(), false);

        assertThat(decision.outcome()).isEqualTo(CREATE_NEW);
        assertThat(decision.reason()).isEqualTo(FIRST_SEEN_UNKNOWN_CLASSIFICATION);
    }

    @Test
    void contentGroundedOpenTypeCreatesAnEventWithoutStructuredTimeOrIdentities() {
        var unknownTime = new NormalizedEventTime(
                EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), "event-time-normalization-v1");
        var identities = new ConfirmedIdentityFacts("identity-resolution-v1", Map.of(), Set.of());
        var mention = new MentionResolutionFacts(
                null,
                unknownTime,
                identities,
                EventLifecycleStatus.PLANNED,
                false,
                "CRUDE_PRODUCTION_CUT",
                "UNCLASSIFIED",
                1,
                true);

        var decision = policy.decide(mention, List.of(), false);

        assertThat(decision.outcome()).isEqualTo(CREATE_NEW);
        assertThat(decision.reason()).isEqualTo(FIRST_SEEN_UNKNOWN_CLASSIFICATION);
    }

    @Test
    void ungroundedOpenTypeStaysUnassignedWhileAClassOnlyDisputeDoesNotBlockIdentity() {
        var unknownTime = new NormalizedEventTime(
                EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), "event-time-normalization-v1");
        var identities = new ConfirmedIdentityFacts("identity-resolution-v1", Map.of(), Set.of());
        var ungrounded = new MentionResolutionFacts(
                null,
                unknownTime,
                identities,
                EventLifecycleStatus.OCCURRED,
                false,
                "CONTRACT_QUOTED",
                "UNCLASSIFIED",
                1);
        var disputed = new MentionResolutionFacts(
                null,
                eligibleMention().time(),
                eligibleMention().identities(),
                EventLifecycleStatus.OCCURRED,
                false,
                "NET_OUTFLOW",
                "DISPUTED",
                2);

        assertThat(policy.decide(ungrounded, List.of(), false).reason()).isEqualTo(UNKNOWN_CLASSIFICATION_UNGROUNDED);
        assertThat(policy.decide(disputed, List.of(), false).reason()).isEqualTo(FIRST_SEEN_UNKNOWN_CLASSIFICATION);
        assertThat(policy.decide(ungrounded, List.of(), false).outcome()).isEqualTo(DEFER_AMBIGUOUS);
        assertThat(policy.decide(disputed, List.of(), false).outcome()).isEqualTo(CREATE_NEW);
    }

    @Test
    void createsColdStartEventWhenRequiredIdentitiesAreProvisional() {
        var buyer = id(10);
        var target = id(11);
        var mention = new MentionResolutionFacts(
                EventType.ACQUISITION,
                eligibleMention().time(),
                new ConfirmedIdentityFacts(
                        "identity-resolution-v1",
                        Map.of(EventArgumentRole.BUYER, Set.of(buyer), EventArgumentRole.TARGET, Set.of(target)),
                        Set.of(),
                        Set.of(buyer, target)),
                EventLifecycleStatus.OCCURRED);

        var decision = policy.decide(mention, List.of(), false);

        assertThat(decision.outcome()).isEqualTo(CREATE_NEW);
        assertThat(decision.reason()).isEqualTo(NO_CANDIDATES);
    }

    @Test
    void createsWhenAllCandidatesHaveHardConflicts() {
        var decision =
                policy.decide(eligibleMention(), List.of(evaluation(1, REJECTED), evaluation(2, REJECTED)), false);

        assertThat(decision.outcome()).isEqualTo(CREATE_NEW);
        assertThat(decision.reason()).isEqualTo(ALL_CANDIDATES_REJECTED);
    }

    @Test
    void attachesOnlySingleAdmissibleCandidateWithAllOthersRejected() {
        var selected = evaluation(1, ADMISSIBLE);

        var decision = policy.decide(eligibleMention(), List.of(selected, evaluation(2, REJECTED)), false);

        assertThat(decision.outcome()).isEqualTo(ATTACH_EXISTING);
        assertThat(decision.reason()).isEqualTo(SINGLE_ADMISSIBLE_CANDIDATE);
        assertThat(decision.selectedEventId()).contains(selected.eventId());
        assertThat(decision.policyVersion()).isEqualTo(ResolutionDecisionPolicy.VERSION);
    }

    @Test
    void defersWhenSeveralCandidatesAreAdmissible() {
        var decision =
                policy.decide(eligibleMention(), List.of(evaluation(1, ADMISSIBLE), evaluation(2, ADMISSIBLE)), false);

        assertThat(decision.outcome()).isEqualTo(DEFER_AMBIGUOUS);
        assertThat(decision.reason()).isEqualTo(MULTIPLE_ADMISSIBLE_CANDIDATES);
    }

    @Test
    void defersWhenAnAdmissibleCandidateCompetesWithAnUnknownCandidate() {
        var unknown =
                policy.decide(eligibleMention(), List.of(evaluation(1, ADMISSIBLE), evaluation(2, UNKNOWN)), false);

        assertThat(unknown.outcome()).isEqualTo(DEFER_AMBIGUOUS);
        assertThat(unknown.reason()).isEqualTo(UNRESOLVED_CANDIDATE);
    }

    @Test
    void preservesAMentionInAProvisionalEventWhenNoCandidateIsAdmissibleYet() {
        var inconsistent =
                policy.decide(eligibleMention(), List.of(evaluation(1, REJECTED), evaluation(2, INCONSISTENT)), false);

        assertThat(inconsistent.outcome()).isEqualTo(CREATE_NEW);
        assertThat(inconsistent.reason()).isEqualTo(NO_ADMISSIBLE_CANDIDATE_PROVISIONAL);
    }

    @Test
    void createsAProvisionalFirstSeenEventAfterEmptyRetrievalWithIncompleteIdentities() {
        var mention = mention(EventType.ACQUISITION, Map.of(EventArgumentRole.BUYER, Set.of(id(10))));

        var decision = policy.decideIncompleteIdentityAfterRetrieval(mention, List.of(), false);

        assertThat(decision.outcome()).isEqualTo(CREATE_NEW);
        assertThat(decision.reason()).isEqualTo(FIRST_SEEN_INCOMPLETE);
    }

    @Test
    void keepsAnIncompleteMentionUnresolvedWhenRetrievalFindsAPossibleEvent() {
        var mention = mention(EventType.ACQUISITION, Map.of(EventArgumentRole.BUYER, Set.of(id(10))));

        var decision = policy.decideIncompleteIdentityAfterRetrieval(mention, List.of(evaluation(1, UNKNOWN)), false);

        assertThat(decision.outcome()).isEqualTo(DEFER_AMBIGUOUS);
        assertThat(decision.reason()).isEqualTo(MISSING_REQUIRED_IDENTITIES);
    }

    @Test
    void uniqueAdmissibleRestatedCauseBindsButCompetingEventsRemainAmbiguous() {
        var plain = mention(EventType.ACQUISITION, Map.of(EventArgumentRole.BUYER, Set.of(id(10))));
        var restated = new MentionResolutionFacts(
                plain.eventType(), plain.time(), plain.identities(), plain.lifecycle(), true);

        var bound = policy.decideIncompleteIdentityAfterRetrieval(
                restated, List.of(evaluation(1, ADMISSIBLE), evaluation(2, REJECTED)), false);
        var ambiguous = policy.decideIncompleteIdentityAfterRetrieval(
                restated, List.of(evaluation(1, ADMISSIBLE), evaluation(2, ADMISSIBLE)), false);
        var nonRestated =
                policy.decideIncompleteIdentityAfterRetrieval(plain, List.of(evaluation(1, ADMISSIBLE)), false);

        assertThat(bound.outcome()).isEqualTo(ATTACH_EXISTING);
        assertThat(bound.selectedEventId()).contains(id(1));
        assertThat(bound.reason()).isEqualTo(SINGLE_ADMISSIBLE_CANDIDATE);
        assertThat(ambiguous.outcome()).isEqualTo(DEFER_AMBIGUOUS);
        assertThat(ambiguous.reason()).isEqualTo(MISSING_REQUIRED_IDENTITIES);
        assertThat(nonRestated.outcome()).isEqualTo(DEFER_AMBIGUOUS);
    }

    @Test
    void confirmedActiveConcurrentBacklogForcesDeferral() {
        var decision = policy.decide(eligibleMention(), List.of(), true);

        assertThat(decision.outcome()).isEqualTo(DEFER_AMBIGUOUS);
        assertThat(decision.reason()).isEqualTo(ACTIVE_CONCURRENT_BACKLOG);
    }

    @Test
    void missingAndInsufficientRequiredIdentitiesCannotCreateEvent() {
        var insufficientMerger = policy.decide(
                mention(EventType.MERGER, Map.of(EventArgumentRole.ORGANIZATION, Set.of(id(20)))), List.of(), false);
        var missingIdentities = policy.decide(
                mention(EventType.ACQUISITION, Map.of(EventArgumentRole.BUYER, Set.of(id(10)))), List.of(), false);

        assertThat(insufficientMerger.outcome()).isEqualTo(DEFER_AMBIGUOUS);
        assertThat(insufficientMerger.reason()).isEqualTo(MISSING_REQUIRED_IDENTITIES);
        assertThat(missingIdentities.outcome()).isEqualTo(DEFER_AMBIGUOUS);
        assertThat(missingIdentities.reason()).isEqualTo(MISSING_REQUIRED_IDENTITIES);
    }

    @Test
    void supportsMergerWithTwoDistinctCanonicalOrganizations() {
        var decision = policy.decide(
                mention(EventType.MERGER, Map.of(EventArgumentRole.ORGANIZATION, Set.of(id(20), id(21)))),
                List.of(),
                false);

        assertThat(decision.outcome()).isEqualTo(CREATE_NEW);
        assertThat(decision.reason()).isEqualTo(NO_CANDIDATES);
    }

    @Test
    void decisionRejectsReasonFromAnotherOutcome() {
        assertThatThrownBy(() -> new EventResolutionDecision(
                        CREATE_NEW, Optional.empty(), SINGLE_ADMISSIBLE_CANDIDATE, ResolutionDecisionPolicy.VERSION))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("requires outcome ATTACH_EXISTING");
    }

    private static CandidateEventEvaluation evaluation(long id, CandidateEvaluationStatus status) {
        var typeCheck = status == REJECTED ? ResolutionCheck.fail(TYPE_CONFLICT) : ResolutionCheck.pass(TYPE_MATCH);
        var timeCheck = status == UNKNOWN
                ? ResolutionCheck.unknown(TIME_UNKNOWN)
                : status == REJECTED ? ResolutionCheck.fail(TIME_CONFLICT) : ResolutionCheck.pass(TIME_OVERLAP);
        return new CandidateEventEvaluation(
                new UUID(0, id),
                1,
                typeCheck,
                timeCheck,
                ResolutionCheck.pass(PARTICIPANT_MATCH),
                ResolutionCheck.pass(LOCATION_NOT_REQUIRED),
                ResolutionCheck.pass(LIFECYCLE_COMPATIBLE),
                status);
    }

    private static MentionResolutionFacts eligibleMention() {
        return mention(
                EventType.ACQUISITION,
                Map.of(EventArgumentRole.BUYER, Set.of(id(10)), EventArgumentRole.TARGET, Set.of(id(11))));
    }

    private static MentionResolutionFacts mention(EventType eventType, Map<EventArgumentRole, Set<UUID>> participants) {
        return new MentionResolutionFacts(
                eventType,
                new NormalizedEventTime(
                        EventTimeKind.EXACT,
                        TimeGranularity.DAY,
                        Optional.of(new CanonicalTimeInterval(
                                Instant.parse("2026-10-24T00:00:00Z"), Instant.parse("2026-10-25T00:00:00Z"))),
                        "event-time-normalization-v1"),
                new ConfirmedIdentityFacts("identity-resolution-v1", participants, Set.of()),
                EventLifecycleStatus.OCCURRED);
    }

    private static UUID id(long value) {
        return new UUID(0, value);
    }
}
