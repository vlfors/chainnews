package dev.vlfors.chainnews.candidates.internal.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CandidateEventFactsTest {
    @Test
    void auditMembershipAndSnapshotVersionsDoNotChangeFactsFingerprint() {
        var first = facts(1, 1);
        var auditOnly = facts(20, 15);

        assertThat(auditOnly.fingerprint()).isEqualTo(first.fingerprint());
    }

    @Test
    void entityRoleAndProvisionalFlagArePartOfFingerprint() {
        var first = facts(1, 1);
        var changed = new CandidateEventFacts(
                first.eventId(),
                2,
                1,
                2,
                first.eventType(),
                first.timeStart(),
                first.timeEndExclusive(),
                first.timeGranularity(),
                first.lifecycleStatus(),
                first.consistencyStatus(),
                first.identityStatus(),
                List.of(new CandidateEventFacts.EntityFact(
                        new UUID(0, 9), "portable", 1, CandidateEntityRole.LOCATION, true)));

        assertThat(changed.fingerprint()).isNotEqualTo(first.fingerprint());
    }

    @Test
    void eligibilityRequiresAConfirmedRecognizedEntityNotAConfirmedEventStatus() {
        var canonical = facts(1, 1);
        var mixed = new CandidateEventFacts(
                canonical.eventId(),
                2,
                1,
                2,
                canonical.eventType(),
                canonical.timeStart(),
                canonical.timeEndExclusive(),
                canonical.timeGranularity(),
                canonical.lifecycleStatus(),
                canonical.consistencyStatus(),
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                List.of(
                        canonical.entities().getFirst(),
                        new CandidateEventFacts.EntityFact(
                                new UUID(0, 10), "context", 1, CandidateEntityRole.SUBJECT, true)));
        var provisionalOnly = new CandidateEventFacts(
                canonical.eventId(),
                3,
                1,
                3,
                canonical.eventType(),
                canonical.timeStart(),
                canonical.timeEndExclusive(),
                canonical.timeGranularity(),
                canonical.lifecycleStatus(),
                canonical.consistencyStatus(),
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                List.of(new CandidateEventFacts.EntityFact(
                        new UUID(0, 10), "context", 1, CandidateEntityRole.SUBJECT, true)));

        assertThat(mixed.candidateEligibility()).isEqualTo(CandidateEventFacts.CandidateEligibility.ELIGIBLE);
        assertThat(provisionalOnly.candidateEligibility())
                .isEqualTo(CandidateEventFacts.CandidateEligibility.NO_CANONICAL_ENTITY);
    }

    @Test
    void rejectsInvalidScoresAndSelfCandidate() {
        assertThatThrownBy(() -> new CandidateSignals(1.01, null, null, null, null, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CausalCandidate(
                        UUID.randomUUID(),
                        new UUID(0, 1),
                        new UUID(0, 1),
                        new CandidateSearchVersion("v1"),
                        CandidateStatus.ACTIVE,
                        Fingerprint.sha256("evaluation"),
                        1,
                        Instant.now(),
                        null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static CandidateEventFacts facts(long membership, long snapshot) {
        return new CandidateEventFacts(
                new UUID(0, 1),
                1,
                membership,
                snapshot,
                CandidateEventType.NATURAL_DISASTER,
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2026-01-02T00:00:00Z"),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(new CandidateEventFacts.EntityFact(
                        new UUID(0, 9), "portable", 1, CandidateEntityRole.LOCATION, false)));
    }
}
