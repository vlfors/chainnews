package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.resolution.ResolutionCheckResult;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateEvent;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.SupportingMention;
import dev.vlfors.chainnews.events.internal.application.resolution.time.CanonicalTimeInterval;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.BUYER;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.ASSET;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.AUTHORITY;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.OPERATOR;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.ORGANIZATION;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.TARGET;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.SUBJECT;
import static dev.vlfors.chainnews.events.internal.application.resolution.ResolutionCheckResult.FAIL;
import static dev.vlfors.chainnews.events.internal.application.resolution.ResolutionCheckResult.PASS;
import static dev.vlfors.chainnews.events.internal.application.resolution.ResolutionCheckResult.UNKNOWN;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEvaluationStatus.ADMISSIBLE;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEvaluationStatus.REJECTED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.EventConsistencyStatus.CONSISTENT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LIFECYCLE_COMPATIBLE;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LIFECYCLE_REGRESSION;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_CONFLICT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_NOT_REQUIRED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_UNKNOWN;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_IDENTITY_RESOLUTION_VERSION_MISMATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_CONTENT_IDENTITY_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_PROVISIONAL_EVENT_COMPLETED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_RESTATED_CAUSE_PROVISIONAL;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_RESTATED_CAUSE_CONTENT_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_UNKNOWN;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_IDENTITY_RESOLUTION_VERSION_MISMATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_CONFLICT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_CONTENT_IDENTITY_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_PROVISIONAL_EVENT_COMPLETED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_NORMALIZATION_VERSION_MISMATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_OVERLAP;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_RESTATED_CAUSE_WINDOW;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_RESTATED_CAUSE_CONTENT_MATCH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CandidateEventVerifierTest {

    private static final String IDENTITY_VERSION = "identity-resolution-v1";
    private static final String TIME_VERSION = "event-time-normalization-v1";
    private static final UUID BUYER_ID = id(1);
    private static final UUID TARGET_ID = id(2);
    private static final UUID OTHER_ID = id(3);
    private static final UUID LOCATION_ID = id(4);

    private final CandidateEventVerifier verifier = new CandidateEventVerifier();

    @Test
    void acceptsCandidateWhenEveryRequiredDimensionPasses() {
        var mention = facts(
                EventType.ACQUISITION,
                time("2026-10-24T00:00:00Z", "2026-10-25T00:00:00Z"),
                identities(Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(TARGET_ID))));
        var candidate = candidate(
                EventType.ACQUISITION,
                time("2026-10-24T12:00:00Z", "2026-10-26T00:00:00Z"),
                identities(Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(TARGET_ID))),
                CONSISTENT);

        var result = verify(mention, candidate);

        assertThat(result.status()).isEqualTo(ADMISSIBLE);
        assertThat(result.typeCheck().result()).isEqualTo(PASS);
        assertThat(result.timeCheck().result()).isEqualTo(PASS);
        assertThat(result.participantCheck().reason()).isEqualTo(PARTICIPANT_MATCH);
    }

    @ParameterizedTest
    @CsvSource({
        "PLANNED, PLANNED, PASS",
        "PLANNED, ONGOING, FAIL",
        "PLANNED, OCCURRED, FAIL",
        "ONGOING, PLANNED, PASS",
        "ONGOING, ONGOING, PASS",
        "ONGOING, OCCURRED, FAIL",
        "OCCURRED, PLANNED, PASS",
        "OCCURRED, ONGOING, PASS",
        "OCCURRED, OCCURRED, PASS"
    })
    void checksLifecycleCompatibility(
            EventLifecycleStatus mentionLifecycle,
            EventLifecycleStatus candidateLifecycle,
            ResolutionCheckResult expected) {
        var mention = facts(
                EventType.ACQUISITION,
                time("2026-10-24T00:00:00Z", "2026-10-25T00:00:00Z"),
                acquisitionIdentities(),
                mentionLifecycle);
        var candidate = candidate(
                EventType.ACQUISITION,
                time("2026-10-24T00:00:00Z", "2026-10-25T00:00:00Z"),
                acquisitionIdentities(),
                CONSISTENT,
                candidateLifecycle);

        var result = verify(mention, candidate);

        assertThat(result.lifecycleCheck().result()).isEqualTo(expected);
        assertThat(result.lifecycleCheck().reason())
                .isEqualTo(expected == PASS ? LIFECYCLE_COMPATIBLE : LIFECYCLE_REGRESSION);
        assertThat(result.status()).isEqualTo(expected == PASS ? ADMISSIBLE : REJECTED);
    }

    @Test
    void rejectsDifferentTypeAsHardConflict() {
        var mention = facts(EventType.ACQUISITION, defaultTime(), acquisitionIdentities());
        var candidate = candidate(EventType.FUNDING, defaultTime(), acquisitionIdentities(), CONSISTENT);

        var result = verify(mention, candidate);

        assertThat(result.typeCheck().result()).isEqualTo(FAIL);
        assertThat(result.status()).isEqualTo(REJECTED);
    }

    @Test
    void acceptsUnclassifiedLabelsFromTheSameBoundedFamilyWhenOtherChecksPass() {
        var identity = identities(Map.of(ORGANIZATION, Set.of(BUYER_ID)));
        var mention = new MentionResolutionFacts(
                null,
                defaultTime(),
                identity,
                EventLifecycleStatus.OCCURRED,
                false,
                "WHEAT_PRICE_FALL",
                "UNCLASSIFIED",
                1);
        var candidate = new CanonicalEventSnapshot(
                id(99),
                null,
                defaultTime(),
                identity,
                7,
                CONSISTENT,
                EventLifecycleStatus.OCCURRED,
                "oil-price-decline",
                "UNCLASSIFIED",
                1);

        var result = verify(mention, candidate);

        assertThat(result.typeCheck().result()).isEqualTo(PASS);
        assertThat(result.status()).isEqualTo(ADMISSIBLE);
    }

    @Test
    void acceptsStrongUnclassifiedParaphrasesOnlyWithASharedIdentityAnchor() {
        var unknown =
                new NormalizedEventTime(EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), TIME_VERSION);
        var identity = identities(Map.of(ASSET, Set.of(BUYER_ID)));
        var mention = new MentionResolutionFacts(
                null,
                unknown,
                identity,
                EventLifecycleStatus.OCCURRED,
                false,
                "VESSEL_SPACE_DECLINE",
                "UNCLASSIFIED",
                1,
                true);
        var candidate = new CanonicalEventSnapshot(
                id(98),
                null,
                unknown,
                identity,
                3,
                CONSISTENT,
                EventLifecycleStatus.OCCURRED,
                "LOWEST_AVAILABLE_VESSEL_SPACE",
                "UNCLASSIFIED",
                1);

        var result = verifier.verify(mention, retrievedCandidate(candidate.eventId(), 3, 0.95), candidate);

        assertThat(result.typeCheck().result()).isEqualTo(PASS);
        assertThat(result.participantCheck().reason()).isEqualTo(PARTICIPANT_MATCH);
        assertThat(result.timeCheck().reason()).isEqualTo(TIME_CONTENT_IDENTITY_MATCH);
        assertThat(result.status()).isEqualTo(ADMISSIBLE);
    }

    @Test
    void acceptsStrongUnclassifiedParaphrasesWithASharedLocationAnchor() {
        var unknown =
                new NormalizedEventTime(EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), TIME_VERSION);
        var identity = new ConfirmedIdentityFacts(IDENTITY_VERSION, Map.of(), Set.of(BUYER_ID));
        var mention = new MentionResolutionFacts(
                null,
                unknown,
                identity,
                EventLifecycleStatus.OCCURRED,
                false,
                "TOKYO_REBUILDING_DEMAND_INCREASE",
                "UNCLASSIFIED",
                1,
                true);
        var candidate = new CanonicalEventSnapshot(
                id(94),
                null,
                unknown,
                identity,
                3,
                CONSISTENT,
                EventLifecycleStatus.OCCURRED,
                "HIGHER_RECONSTRUCTION_DEMAND",
                "UNCLASSIFIED",
                1);

        var result = verifier.verify(mention, retrievedCandidate(candidate.eventId(), 3, 0.95), candidate);

        assertThat(result.typeCheck().result()).isEqualTo(PASS);
        assertThat(result.participantCheck().reason()).isEqualTo(PARTICIPANT_CONTENT_IDENTITY_MATCH);
        assertThat(result.locationCheck().reason()).isEqualTo(LOCATION_MATCH);
        assertThat(result.timeCheck().reason()).isEqualTo(TIME_CONTENT_IDENTITY_MATCH);
        assertThat(result.status()).isEqualTo(ADMISSIBLE);
    }

    @Test
    void rejectsWeakConflictingOrUnanchoredUnclassifiedParaphrases() {
        var unknown =
                new NormalizedEventTime(EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), TIME_VERSION);
        var identity = identities(Map.of(ASSET, Set.of(BUYER_ID)));
        var otherIdentity = identities(Map.of(ASSET, Set.of(OTHER_ID)));
        var mention = new MentionResolutionFacts(
                null,
                unknown,
                identity,
                EventLifecycleStatus.OCCURRED,
                false,
                "VESSEL_SPACE_DECLINE",
                "UNCLASSIFIED",
                1,
                true);
        var paraphrase = new CanonicalEventSnapshot(
                id(97),
                null,
                unknown,
                identity,
                3,
                CONSISTENT,
                EventLifecycleStatus.OCCURRED,
                "LOWEST_AVAILABLE_VESSEL_SPACE",
                "UNCLASSIFIED",
                1);
        var unanchored = new CanonicalEventSnapshot(
                id(96),
                null,
                unknown,
                otherIdentity,
                3,
                CONSISTENT,
                EventLifecycleStatus.OCCURRED,
                "LOWEST_AVAILABLE_VESSEL_SPACE",
                "UNCLASSIFIED",
                1);
        var opposite = new CanonicalEventSnapshot(
                id(95),
                null,
                unknown,
                identity,
                3,
                CONSISTENT,
                EventLifecycleStatus.OCCURRED,
                "VESSEL_SPACE_RISE",
                "UNCLASSIFIED",
                1);

        assertThat(verifier.verify(mention, retrievedCandidate(paraphrase.eventId(), 3, 0.91), paraphrase)
                        .status())
                .as("weak semantic match")
                .isEqualTo(REJECTED);
        var unanchoredResult = verifier.verify(mention, retrievedCandidate(unanchored.eventId(), 3, 0.99), unanchored);
        assertThat(unanchoredResult.typeCheck().result())
                .as("semantic fallback requires an identity anchor")
                .isEqualTo(FAIL);
        assertThat(unanchoredResult.status()).as("different identity").isEqualTo(REJECTED);
        assertThat(verifier.verify(mention, retrievedCandidate(opposite.eventId(), 3, 0.99), opposite)
                        .status())
                .as("opposite movement direction")
                .isEqualTo(REJECTED);
    }

    @Test
    void rejectsUnclassifiedLabelsFromDifferentFamilies() {
        var identity = identities(Map.of(ORGANIZATION, Set.of(BUYER_ID)));
        var mention = new MentionResolutionFacts(
                null,
                defaultTime(),
                identity,
                EventLifecycleStatus.OCCURRED,
                false,
                "PUBLIC_STATEMENT",
                "UNCLASSIFIED",
                1);
        var candidate = new CanonicalEventSnapshot(
                id(99),
                null,
                defaultTime(),
                identity,
                7,
                CONSISTENT,
                EventLifecycleStatus.OCCURRED,
                "PRODUCTION_REDUCTION",
                "UNCLASSIFIED",
                1);

        var result = verify(mention, candidate);

        assertThat(result.typeCheck().result()).isEqualTo(FAIL);
        assertThat(result.status()).isEqualTo(REJECTED);
    }

    @Test
    void acceptsAContentGroundedOpenCandidateOnlyAtVeryHighSimilarity() {
        var unknownTime =
                new NormalizedEventTime(EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), TIME_VERSION);
        var emptyIdentities = identities(Map.of());
        var mention = new MentionResolutionFacts(
                null,
                unknownTime,
                emptyIdentities,
                EventLifecycleStatus.PLANNED,
                false,
                "CRUDE_PRODUCTION_CUT",
                "UNCLASSIFIED",
                1,
                true);
        var candidate = new CanonicalEventSnapshot(
                id(99),
                null,
                unknownTime,
                emptyIdentities,
                7,
                CONSISTENT,
                EventLifecycleStatus.PLANNED,
                "CRUDE_PRODUCTION_CUT",
                "UNCLASSIFIED",
                1);

        var result = verifier.verify(
                mention, retrievedCandidate(candidate.eventId(), candidate.membershipVersion(), 0.95), candidate);

        assertThat(result.status()).isEqualTo(ADMISSIBLE);
        assertThat(result.timeCheck().reason()).isEqualTo(TIME_CONTENT_IDENTITY_MATCH);
        assertThat(result.participantCheck().reason()).isEqualTo(PARTICIPANT_CONTENT_IDENTITY_MATCH);
    }

    @Test
    void keepsAContentOnlyOpenCandidateUnknownBelowTheSimilarityThreshold() {
        var unknownTime =
                new NormalizedEventTime(EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), TIME_VERSION);
        var emptyIdentities = identities(Map.of());
        var mention = new MentionResolutionFacts(
                null,
                unknownTime,
                emptyIdentities,
                EventLifecycleStatus.PLANNED,
                false,
                "CRUDE_PRODUCTION_CUT",
                "UNCLASSIFIED",
                1,
                true);
        var candidate = new CanonicalEventSnapshot(
                id(99),
                null,
                unknownTime,
                emptyIdentities,
                7,
                CONSISTENT,
                EventLifecycleStatus.PLANNED,
                "CRUDE_PRODUCTION_CUT",
                "UNCLASSIFIED",
                1);

        var result = verifier.verify(
                mention, retrievedCandidate(candidate.eventId(), candidate.membershipVersion(), 0.91), candidate);

        assertThat(result.status()).isEqualTo(CandidateEvaluationStatus.UNKNOWN);
        assertThat(result.timeCheck().reason()).isEqualTo(ResolutionReasonCode.TIME_UNKNOWN);
        assertThat(result.participantCheck().reason()).isEqualTo(PARTICIPANT_UNKNOWN);
    }

    @Test
    void rejectsAdjacentHalfOpenTimesAsHardConflict() {
        var mention = facts(
                EventType.ACQUISITION, time("2026-10-24T00:00:00Z", "2026-10-25T00:00:00Z"), acquisitionIdentities());
        var candidate = candidate(
                EventType.ACQUISITION,
                time("2026-10-25T00:00:00Z", "2026-10-26T00:00:00Z"),
                acquisitionIdentities(),
                CONSISTENT);

        var result = verify(mention, candidate);

        assertThat(result.timeCheck()).isEqualTo(new ResolutionCheck(FAIL, TIME_CONFLICT));
        assertThat(result.status()).isEqualTo(REJECTED);
    }

    @Test
    void treatsMissingRequiredParticipantAsUnknown() {
        var mention = facts(EventType.ACQUISITION, defaultTime(), identities(Map.of(BUYER, Set.of(BUYER_ID))));
        var candidate = candidate(EventType.ACQUISITION, defaultTime(), acquisitionIdentities(), CONSISTENT);

        var result = verify(mention, candidate);

        assertThat(result.participantCheck()).isEqualTo(new ResolutionCheck(UNKNOWN, PARTICIPANT_UNKNOWN));
        assertThat(result.status()).isEqualTo(CandidateEvaluationStatus.UNKNOWN);
    }

    @Test
    void rejectsConfirmedRequiredParticipantMismatch() {
        var mention = facts(EventType.ACQUISITION, defaultTime(), acquisitionIdentities());
        var candidate = candidate(
                EventType.ACQUISITION,
                defaultTime(),
                identities(Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(OTHER_ID))),
                CONSISTENT);

        var result = verify(mention, candidate);

        assertThat(result.participantCheck().result()).isEqualTo(FAIL);
        assertThat(result.status()).isEqualTo(REJECTED);
    }

    @Test
    void anyOfParticipantRequirementPassesWhenOneRoleMatches() {
        var mention = facts(EventType.DATA_BREACH, defaultTime(), identities(Map.of(TARGET, Set.of(TARGET_ID))));
        var candidate = candidate(
                EventType.DATA_BREACH,
                defaultTime(),
                identities(Map.of(TARGET, Set.of(TARGET_ID), OPERATOR, Set.of(OTHER_ID))),
                CONSISTENT);

        var result = verify(mention, candidate);

        assertThat(result.participantCheck()).isEqualTo(new ResolutionCheck(PASS, PARTICIPANT_MATCH));
        assertThat(result.status()).isEqualTo(ADMISSIBLE);
    }

    @Test
    void comparesLocationSeparatelyForLocationIdentityTypes() {
        var mention = facts(EventType.NATURAL_DISASTER, defaultTime(), identities(Map.of(), Set.of(LOCATION_ID)));
        var matching = candidate(
                EventType.NATURAL_DISASTER, defaultTime(), identities(Map.of(), Set.of(LOCATION_ID)), CONSISTENT);
        var conflicting = candidate(
                EventType.NATURAL_DISASTER, defaultTime(), identities(Map.of(), Set.of(OTHER_ID)), CONSISTENT);
        var missing = candidate(EventType.NATURAL_DISASTER, defaultTime(), identities(Map.of(), Set.of()), CONSISTENT);

        assertThat(verify(mention, matching).locationCheck()).isEqualTo(new ResolutionCheck(PASS, LOCATION_MATCH));
        assertThat(verify(mention, conflicting).locationCheck())
                .isEqualTo(new ResolutionCheck(FAIL, LOCATION_CONFLICT));
        assertThat(verify(mention, missing).locationCheck()).isEqualTo(new ResolutionCheck(UNKNOWN, LOCATION_UNKNOWN));
    }

    @Test
    void crossDimensionAnyOfAcceptsLocationAlternative() {
        var mention =
                facts(EventType.HAZARDOUS_MATERIAL_RELEASE, defaultTime(), identities(Map.of(), Set.of(LOCATION_ID)));
        var candidate = candidate(
                EventType.HAZARDOUS_MATERIAL_RELEASE,
                defaultTime(),
                identities(Map.of(), Set.of(LOCATION_ID)),
                CONSISTENT);

        var result = verify(mention, candidate);

        assertThat(result.participantCheck()).isEqualTo(new ResolutionCheck(PASS, PARTICIPANT_MATCH));
        assertThat(result.locationCheck()).isEqualTo(new ResolutionCheck(PASS, LOCATION_NOT_REQUIRED));
        assertThat(result.status()).isEqualTo(ADMISSIBLE);
    }

    @Test
    void mergerRequiresTwoMatchingCanonicalOrganizations() {
        var mention =
                facts(EventType.MERGER, defaultTime(), identities(Map.of(ORGANIZATION, Set.of(BUYER_ID, TARGET_ID))));
        var matching = candidate(
                EventType.MERGER,
                defaultTime(),
                identities(Map.of(ORGANIZATION, Set.of(BUYER_ID, TARGET_ID, OTHER_ID))),
                CONSISTENT);
        var partialMatch = candidate(
                EventType.MERGER,
                defaultTime(),
                identities(Map.of(ORGANIZATION, Set.of(BUYER_ID, OTHER_ID))),
                CONSISTENT);
        var insufficient = candidate(
                EventType.MERGER, defaultTime(), identities(Map.of(ORGANIZATION, Set.of(BUYER_ID))), CONSISTENT);

        assertThat(verify(mention, matching).status()).isEqualTo(ADMISSIBLE);
        assertThat(verify(mention, partialMatch).status()).isEqualTo(REJECTED);
        assertThat(verify(mention, insufficient).status()).isEqualTo(CandidateEvaluationStatus.UNKNOWN);
    }

    @Test
    void differentConstraintVersionsAreUnknown() {
        var mention = facts(EventType.ACQUISITION, defaultTime(), acquisitionIdentities());
        var candidate = candidate(
                EventType.ACQUISITION,
                time("2026-10-24T00:00:00Z", "2026-10-25T00:00:00Z", "event-time-normalization-incompatible"),
                identities(
                        "identity-resolution-v2", Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(TARGET_ID)), Set.of()),
                CONSISTENT);

        var result = verify(mention, candidate);

        assertThat(result.timeCheck().reason()).isEqualTo(TIME_NORMALIZATION_VERSION_MISMATCH);
        assertThat(result.participantCheck().reason()).isEqualTo(PARTICIPANT_IDENTITY_RESOLUTION_VERSION_MISMATCH);
        assertThat(result.status()).isEqualTo(CandidateEvaluationStatus.UNKNOWN);
    }

    /** REL-51: a mention re-resolved under v7 can still match an Event resolved under v6. */
    @Test
    void comparesParticipantsAcrossComparableEntityResolutionVersions() {
        var ids = Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(TARGET_ID));
        var mention = facts(EventType.ACQUISITION, defaultTime(), identities("entity-resolution-v7", ids, Set.of()));
        var candidate = candidate(
                EventType.ACQUISITION, defaultTime(), identities("entity-resolution-v6", ids, Set.of()), CONSISTENT);
        var older = candidate(
                EventType.ACQUISITION, defaultTime(), identities("entity-resolution-v5", ids, Set.of()), CONSISTENT);

        assertThat(verify(mention, candidate).participantCheck().reason())
                .isNotEqualTo(PARTICIPANT_IDENTITY_RESOLUTION_VERSION_MISMATCH);
        assertThat(verify(mention, older).participantCheck().reason())
                .isEqualTo(PARTICIPANT_IDENTITY_RESOLUTION_VERSION_MISMATCH);
        assertThat(ConfirmedIdentityFacts.comparable("entity-resolution-v6", "entity-resolution-v7"))
                .isTrue();
        assertThat(ConfirmedIdentityFacts.comparable("entity-resolution-unavailable", "entity-resolution-v7"))
                .isFalse();
    }

    @Test
    void comparesTimeAcrossComparableNormalizationVersions() {
        var mention = facts(
                EventType.ACQUISITION,
                time("2026-10-24T00:00:00Z", "2026-10-25T00:00:00Z", "event-time-normalization-v2"),
                acquisitionIdentities());
        var candidate = candidate(
                EventType.ACQUISITION,
                time("2026-10-24T00:00:00Z", "2026-10-25T00:00:00Z", "event-time-normalization-v1"),
                acquisitionIdentities(),
                CONSISTENT);

        var result = verify(mention, candidate);

        assertThat(result.timeCheck().result()).isEqualTo(PASS);
        assertThat(result.timeCheck().reason()).isEqualTo(TIME_OVERLAP);
    }

    @Test
    void inconsistentCanonicalEventCannotBeAdmissible() {
        var mention = facts(EventType.ACQUISITION, defaultTime(), acquisitionIdentities());
        var candidate = candidate(
                EventType.ACQUISITION, defaultTime(), acquisitionIdentities(), EventConsistencyStatus.INCONSISTENT);

        assertThat(verify(mention, candidate).status()).isEqualTo(CandidateEvaluationStatus.INCONSISTENT);
    }

    @Test
    void rejectsStaleMembershipSnapshotBeforeVerification() {
        var mention = facts(EventType.ACQUISITION, defaultTime(), acquisitionIdentities());
        var candidate = candidate(EventType.ACQUISITION, defaultTime(), acquisitionIdentities(), CONSISTENT);
        var staleRetrievedCandidate = retrievedCandidate(candidate.eventId(), candidate.membershipVersion() - 1);

        assertThatThrownBy(() -> verifier.verify(mention, staleRetrievedCandidate, candidate))
                .isInstanceOf(StaleCandidateSnapshotException.class)
                .satisfies(exception -> {
                    var stale = (StaleCandidateSnapshotException) exception;
                    assertThat(stale.eventId()).isEqualTo(candidate.eventId());
                    assertThat(stale.retrievedMembershipVersion()).isEqualTo(6);
                    assertThat(stale.currentMembershipVersion()).isEqualTo(7);
                });
    }

    @Test
    void restatedCauseCarryingTheEffectDateMatchesAnEarlierEventWithinTheLookback() {
        var restated = restated(time("2026-10-23T00:00:00Z", "2026-10-24T00:00:00Z"), acquisitionIdentities());
        var original = candidate(
                EventType.ACQUISITION,
                time("2026-10-22T00:00:00Z", "2026-10-23T00:00:00Z"),
                acquisitionIdentities(),
                CONSISTENT);

        var result = verify(restated, original);

        assertThat(result.timeCheck()).isEqualTo(new ResolutionCheck(PASS, TIME_RESTATED_CAUSE_WINDOW));
        assertThat(result.status()).isEqualTo(CandidateEvaluationStatus.ADMISSIBLE);
        assertThat(verify(
                                facts(
                                        EventType.ACQUISITION,
                                        time("2026-10-23T00:00:00Z", "2026-10-24T00:00:00Z"),
                                        acquisitionIdentities()),
                                original)
                        .timeCheck()
                        .result())
                .isEqualTo(FAIL);
    }

    @Test
    void restatedCauseStillConflictsWithALaterEventOrOneBeyondTheLookback() {
        var restated = restated(time("2026-10-23T00:00:00Z", "2026-10-24T00:00:00Z"), acquisitionIdentities());
        var later = candidate(
                EventType.ACQUISITION,
                time("2026-10-27T00:00:00Z", "2026-10-28T00:00:00Z"),
                acquisitionIdentities(),
                CONSISTENT);
        var tooEarly = candidate(
                EventType.ACQUISITION,
                time("2026-10-15T00:00:00Z", "2026-10-16T00:00:00Z"),
                acquisitionIdentities(),
                CONSISTENT);

        assertThat(verify(restated, later).timeCheck()).isEqualTo(new ResolutionCheck(FAIL, TIME_CONFLICT));
        assertThat(verify(restated, tooEarly).timeCheck()).isEqualTo(new ResolutionCheck(FAIL, TIME_CONFLICT));
    }

    @Test
    void restatedCauseToleratesDifferentProvisionalParticipantsButNotDifferentConfirmedOnes() {
        var restatedTarget = id(30);
        var originalTarget = id(31);
        var restated = restated(
                defaultTime(),
                new ConfirmedIdentityFacts(
                        IDENTITY_VERSION,
                        Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(restatedTarget)),
                        Set.of(),
                        Set.of(restatedTarget)));
        var original = candidate(
                EventType.ACQUISITION,
                defaultTime(),
                new ConfirmedIdentityFacts(
                        IDENTITY_VERSION,
                        Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(originalTarget)),
                        Set.of(),
                        Set.of(originalTarget)),
                CONSISTENT);
        var confirmedMismatch = candidate(
                EventType.ACQUISITION,
                defaultTime(),
                identities(Map.of(BUYER, Set.of(OTHER_ID), TARGET, Set.of(originalTarget))),
                CONSISTENT);

        assertThat(verify(restated, original).participantCheck())
                .isEqualTo(new ResolutionCheck(PASS, PARTICIPANT_RESTATED_CAUSE_PROVISIONAL));
        assertThat(verify(restated, original).status()).isEqualTo(CandidateEvaluationStatus.ADMISSIBLE);
        assertThat(verify(restated, confirmedMismatch).participantCheck().result())
                .isEqualTo(FAIL);
        var plain = facts(EventType.ACQUISITION, defaultTime(), restated.identities());
        assertThat(verify(plain, original).participantCheck().result()).isEqualTo(FAIL);
    }

    /** REL-52 G1: «Spot XRP ETFs» vs «U.S. spot Ethereum ETFs» — the only role differs, nothing else is shared. */
    @Test
    void restatedCauseWithOnlyDifferentProvisionalParticipantsIsADifferentEvent() {
        var xrpFunds = id(40);
        var ethFunds = id(41);
        var restated = restated(
                defaultTime(),
                new ConfirmedIdentityFacts(
                        IDENTITY_VERSION,
                        Map.of(BUYER, Set.of(xrpFunds), TARGET, Set.of(xrpFunds)),
                        Set.of(),
                        Set.of(xrpFunds)));
        var original = candidate(
                EventType.ACQUISITION,
                defaultTime(),
                new ConfirmedIdentityFacts(
                        IDENTITY_VERSION,
                        Map.of(BUYER, Set.of(ethFunds), TARGET, Set.of(ethFunds)),
                        Set.of(),
                        Set.of(ethFunds)),
                CONSISTENT);

        assertThat(verify(restated, original).participantCheck())
                .isEqualTo(new ResolutionCheck(FAIL, ResolutionReasonCode.PARTICIPANT_CONFLICT));
        assertThat(verify(restated, original).status()).isEqualTo(REJECTED);
    }

    @Test
    void highlySimilarGroundedRestatementClosesOnlyProvisionalWordingAndUnknownTime() {
        var production = id(42);
        var crudeProduction = id(43);
        var mentionIdentities = new ConfirmedIdentityFacts(
                IDENTITY_VERSION, Map.of(ASSET, Set.of(production)), Set.of(), Set.of(production));
        var candidateIdentities = new ConfirmedIdentityFacts(
                IDENTITY_VERSION, Map.of(ASSET, Set.of(crudeProduction)), Set.of(), Set.of(crudeProduction));
        var unknown =
                new NormalizedEventTime(EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), TIME_VERSION);
        var restated = new MentionResolutionFacts(
                EventType.PRODUCTION_CHANGE,
                unknown,
                mentionIdentities,
                EventLifecycleStatus.OCCURRED,
                true,
                "PRODUCTION_CHANGE",
                "MAPPED",
                1,
                true);
        var original = candidate(
                EventType.PRODUCTION_CHANGE, unknown, candidateIdentities, CONSISTENT, EventLifecycleStatus.PLANNED);

        var result = verifier.verify(
                restated, retrievedCandidate(original.eventId(), original.membershipVersion(), 0.95), original);

        assertThat(result.participantCheck())
                .isEqualTo(new ResolutionCheck(PASS, PARTICIPANT_RESTATED_CAUSE_CONTENT_MATCH));
        assertThat(result.timeCheck()).isEqualTo(new ResolutionCheck(PASS, TIME_RESTATED_CAUSE_CONTENT_MATCH));
        assertThat(result.status()).isEqualTo(ADMISSIBLE);
    }

    @Test
    void semanticRestatementGuardDoesNotCloseWeakSimilarityOrConfirmedIdentityConflict() {
        var first = id(44);
        var second = id(45);
        var provisionalFirst =
                new ConfirmedIdentityFacts(IDENTITY_VERSION, Map.of(ASSET, Set.of(first)), Set.of(), Set.of(first));
        var provisionalSecond =
                new ConfirmedIdentityFacts(IDENTITY_VERSION, Map.of(ASSET, Set.of(second)), Set.of(), Set.of(second));
        var unknown =
                new NormalizedEventTime(EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), TIME_VERSION);
        var restated = new MentionResolutionFacts(
                EventType.PRODUCTION_CHANGE,
                unknown,
                provisionalFirst,
                EventLifecycleStatus.OCCURRED,
                true,
                "PRODUCTION_CHANGE",
                "MAPPED",
                1,
                true);
        var provisionalCandidate = candidate(
                EventType.PRODUCTION_CHANGE, unknown, provisionalSecond, CONSISTENT, EventLifecycleStatus.PLANNED);
        var confirmedCandidate = candidate(
                EventType.PRODUCTION_CHANGE,
                unknown,
                identities(Map.of(ASSET, Set.of(second))),
                CONSISTENT,
                EventLifecycleStatus.PLANNED);

        assertThat(verifier.verify(
                                restated,
                                retrievedCandidate(
                                        provisionalCandidate.eventId(), provisionalCandidate.membershipVersion(), 0.91),
                                provisionalCandidate)
                        .status())
                .isEqualTo(REJECTED);
        assertThat(verifier.verify(
                                restated,
                                retrievedCandidate(
                                        confirmedCandidate.eventId(), confirmedCandidate.membershipVersion(), 0.99),
                                confirmedCandidate)
                        .status())
                .isEqualTo(REJECTED);
    }

    /** REL-65: «oil prices jumped» (crude oil) restates the Event about Brent; unrelated assets stay a conflict. */
    @Test
    void restatedCauseMatchesACatalogRelativeOfTheParticipantOnly() {
        var crude = id(50);
        var brent = id(51);
        var related = new CandidateEventVerifier((left, right) -> left.contains(crude) && right.contains(brent));
        var restated = new MentionResolutionFacts(
                EventType.ACQUISITION,
                defaultTime(),
                new ConfirmedIdentityFacts(
                        IDENTITY_VERSION, Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(crude)), Set.of()),
                EventLifecycleStatus.OCCURRED,
                true);
        var brentEvent = candidate(
                EventType.ACQUISITION,
                defaultTime(),
                new ConfirmedIdentityFacts(
                        IDENTITY_VERSION, Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(brent)), Set.of()),
                CONSISTENT);
        var plain = new MentionResolutionFacts(
                EventType.ACQUISITION, defaultTime(), restated.identities(), EventLifecycleStatus.OCCURRED, false);

        assertThat(related.verify(
                                restated,
                                retrievedCandidate(brentEvent.eventId(), brentEvent.membershipVersion()),
                                brentEvent)
                        .participantCheck())
                .isEqualTo(new ResolutionCheck(PASS, ResolutionReasonCode.PARTICIPANT_RESTATED_CAUSE_RELATED));
        assertThat(related.verify(
                                plain,
                                retrievedCandidate(brentEvent.eventId(), brentEvent.membershipVersion()),
                                brentEvent)
                        .participantCheck()
                        .result())
                .as("only a restated cause")
                .isEqualTo(FAIL);
        assertThat(verify(restated, brentEvent).participantCheck().result())
                .as("no catalog relation")
                .isEqualTo(FAIL);
    }

    @Test
    void relatedOilRestatementWithUnknownTimeMergesOnlyWhenMovementDirectionMatches() {
        var crude = id(52);
        var brent = id(53);
        var related = new CandidateEventVerifier((left, right) -> left.contains(crude) && right.contains(brent));
        var unknown =
                new NormalizedEventTime(EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), TIME_VERSION);
        var mention = new MentionResolutionFacts(
                EventType.MARKET_MOVEMENT,
                unknown,
                identities(Map.of(ASSET, Set.of(crude))),
                EventLifecycleStatus.OCCURRED,
                true,
                "OIL_PRICE_JUMP",
                "MAPPED",
                1,
                true);
        var rising = new CanonicalEventSnapshot(
                id(54),
                EventType.MARKET_MOVEMENT,
                unknown,
                identities(Map.of(ASSET, Set.of(brent))),
                1,
                CONSISTENT,
                EventLifecycleStatus.OCCURRED,
                "BRENT_PRICE_RISE",
                "MAPPED",
                1);
        var falling = new CanonicalEventSnapshot(
                id(55),
                EventType.MARKET_MOVEMENT,
                unknown,
                identities(Map.of(ASSET, Set.of(brent))),
                1,
                CONSISTENT,
                EventLifecycleStatus.OCCURRED,
                "BRENT_PRICE_DECLINE",
                "MAPPED",
                1);

        assertThat(related.verify(mention, retrievedCandidate(rising.eventId(), 1, 0.75), rising)
                        .status())
                .isEqualTo(CandidateEvaluationStatus.UNKNOWN);
        assertThat(related.verify(mention, retrievedCandidate(rising.eventId(), 1, 0.95), rising)
                        .status())
                .isEqualTo(ADMISSIBLE);
        assertThat(related.verify(mention, retrievedCandidate(falling.eventId(), 1, 0.95), falling)
                        .status())
                .isEqualTo(CandidateEvaluationStatus.UNKNOWN);
    }

    @Test
    void highlySimilarRestatementCanCloseAMissingRequiredRoleWhenAnotherParticipantAnchorsIt() {
        var organization = id(56);
        var product = id(57);
        var unknown =
                new NormalizedEventTime(EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), TIME_VERSION);
        var mention = new MentionResolutionFacts(
                EventType.PRODUCTION_CHANGE,
                unknown,
                identities(Map.of(ORGANIZATION, Set.of(organization))),
                EventLifecycleStatus.OCCURRED,
                true,
                "PRODUCTION_CUT",
                "MAPPED",
                1,
                true);
        var original = new CanonicalEventSnapshot(
                id(58),
                EventType.PRODUCTION_CHANGE,
                unknown,
                identities(Map.of(ORGANIZATION, Set.of(organization), ASSET, Set.of(product))),
                1,
                CONSISTENT,
                EventLifecycleStatus.PLANNED,
                "PRODUCTION_CHANGE",
                "MAPPED",
                1);

        var result = verifier.verify(mention, retrievedCandidate(original.eventId(), 1, 0.95), original);

        assertThat(result.participantCheck().reason()).isEqualTo(PARTICIPANT_RESTATED_CAUSE_CONTENT_MATCH);
        assertThat(result.timeCheck().reason()).isEqualTo(TIME_RESTATED_CAUSE_CONTENT_MATCH);
        assertThat(result.status()).isEqualTo(ADMISSIBLE);
    }

    @Test
    void completeMentionEnrichesUniqueProvisionalEndpointWithSameParticipantIdentity() {
        var authority = id(59);
        var subject = id(60);
        var unknown =
                new NormalizedEventTime(EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), TIME_VERSION);
        var source = new MentionResolutionFacts(
                EventType.REGULATORY_DECISION,
                defaultTime(),
                identities(Map.of(AUTHORITY, Set.of(authority), SUBJECT, Set.of(subject))),
                EventLifecycleStatus.OCCURRED,
                false,
                "UNSEEN_SCRIPTED_REGULATORY_DECISION",
                "MAPPED",
                1,
                true);
        var endpoint = new CanonicalEventSnapshot(
                id(61),
                EventType.REGULATORY_DECISION,
                unknown,
                new ConfirmedIdentityFacts(
                        IDENTITY_VERSION, Map.of(SUBJECT, Set.of(subject)), Set.of(), Set.of(subject)),
                1,
                CONSISTENT,
                EventLifecycleStatus.OCCURRED,
                "UNSEEN_SCRIPTED_REGULATORY_DECISION",
                "MAPPED",
                1);

        var result = verifier.verify(source, retrievedCandidate(endpoint.eventId(), 1, 0.99), endpoint);

        assertThat(result.participantCheck().reason()).isEqualTo(PARTICIPANT_PROVISIONAL_EVENT_COMPLETED);
        assertThat(result.timeCheck().reason()).isEqualTo(TIME_PROVISIONAL_EVENT_COMPLETED);
        assertThat(result.status()).isEqualTo(ADMISSIBLE);
    }

    @Test
    void completeMentionDoesNotEnrichProvisionalEndpointWithoutParticipantAnchor() {
        var source = new MentionResolutionFacts(
                EventType.REGULATORY_DECISION,
                defaultTime(),
                identities(Map.of(AUTHORITY, Set.of(id(62)), SUBJECT, Set.of(id(63)))),
                EventLifecycleStatus.OCCURRED,
                false,
                "UNSEEN_SCRIPTED_REGULATORY_DECISION",
                "MAPPED",
                1,
                true);
        var endpointSubject = id(64);
        var endpoint = new CanonicalEventSnapshot(
                id(65),
                EventType.REGULATORY_DECISION,
                new NormalizedEventTime(EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, Optional.empty(), TIME_VERSION),
                new ConfirmedIdentityFacts(
                        IDENTITY_VERSION, Map.of(SUBJECT, Set.of(endpointSubject)), Set.of(), Set.of(endpointSubject)),
                1,
                CONSISTENT,
                EventLifecycleStatus.OCCURRED,
                "UNSEEN_SCRIPTED_REGULATORY_DECISION",
                "MAPPED",
                1);

        var result = verifier.verify(source, retrievedCandidate(endpoint.eventId(), 1, 0.99), endpoint);

        assertThat(result.participantCheck().reason()).isEqualTo(ResolutionReasonCode.PARTICIPANT_CONFLICT);
        assertThat(result.timeCheck().reason()).isEqualTo(ResolutionReasonCode.TIME_UNKNOWN);
        assertThat(result.status()).isEqualTo(REJECTED);
    }

    private static MentionResolutionFacts restated(NormalizedEventTime time, ConfirmedIdentityFacts identities) {
        return new MentionResolutionFacts(EventType.ACQUISITION, time, identities, EventLifecycleStatus.OCCURRED, true);
    }

    private CandidateEventEvaluation verify(MentionResolutionFacts mention, CanonicalEventSnapshot candidate) {
        return verifier.verify(
                mention, retrievedCandidate(candidate.eventId(), candidate.membershipVersion()), candidate);
    }

    private static CandidateEvent retrievedCandidate(UUID eventId, long membershipVersion) {
        return retrievedCandidate(eventId, membershipVersion, 0.9);
    }

    private static CandidateEvent retrievedCandidate(UUID eventId, long membershipVersion, double similarity) {
        return new CandidateEvent(
                eventId,
                List.of(new SupportingMention(id(80), similarity, 1, id(81), 1)),
                similarity,
                1,
                membershipVersion);
    }

    private static MentionResolutionFacts facts(
            EventType type, NormalizedEventTime time, ConfirmedIdentityFacts identities) {
        return facts(type, time, identities, EventLifecycleStatus.OCCURRED);
    }

    private static MentionResolutionFacts facts(
            EventType type,
            NormalizedEventTime time,
            ConfirmedIdentityFacts identities,
            EventLifecycleStatus lifecycle) {
        return new MentionResolutionFacts(type, time, identities, lifecycle);
    }

    private static CanonicalEventSnapshot candidate(
            EventType type,
            NormalizedEventTime time,
            ConfirmedIdentityFacts identities,
            EventConsistencyStatus status) {
        return candidate(type, time, identities, status, EventLifecycleStatus.OCCURRED);
    }

    private static CanonicalEventSnapshot candidate(
            EventType type,
            NormalizedEventTime time,
            ConfirmedIdentityFacts identities,
            EventConsistencyStatus status,
            EventLifecycleStatus lifecycle) {
        return new CanonicalEventSnapshot(id(99), type, time, identities, 7, status, lifecycle);
    }

    private static ConfirmedIdentityFacts acquisitionIdentities() {
        return identities(Map.of(BUYER, Set.of(BUYER_ID), TARGET, Set.of(TARGET_ID)));
    }

    private static ConfirmedIdentityFacts identities(Map<EventArgumentRole, Set<UUID>> participants) {
        return identities(participants, Set.of());
    }

    private static ConfirmedIdentityFacts identities(
            Map<EventArgumentRole, Set<UUID>> participants, Set<UUID> locations) {
        return identities(IDENTITY_VERSION, participants, locations);
    }

    private static ConfirmedIdentityFacts identities(
            String version, Map<EventArgumentRole, Set<UUID>> participants, Set<UUID> locations) {
        return new ConfirmedIdentityFacts(version, participants, locations);
    }

    private static NormalizedEventTime defaultTime() {
        return time("2026-10-24T00:00:00Z", "2026-10-25T00:00:00Z");
    }

    private static NormalizedEventTime time(String start, String end) {
        return time(start, end, TIME_VERSION);
    }

    private static NormalizedEventTime time(String start, String end, String version) {
        return new NormalizedEventTime(
                EventTimeKind.EXACT,
                TimeGranularity.DAY,
                Optional.of(new CanonicalTimeInterval(Instant.parse(start), Instant.parse(end))),
                version);
    }

    private static UUID id(long value) {
        return new UUID(0, value);
    }
}
