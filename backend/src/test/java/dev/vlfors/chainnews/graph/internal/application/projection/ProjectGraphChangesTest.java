package dev.vlfors.chainnews.graph.internal.application.projection;

import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;
import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationView;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProjectGraphChangesTest {
    private final RecordingStore store = new RecordingStore();
    private final ProjectGraphChanges projector = new ProjectGraphChanges(store);

    @Test
    void mapsOnlyActiveAllowListedRelationAndPreservesScoreKind() {
        var view = relation("CONTRIBUTES_TO", "ACTIVE", 2);

        assertThat(projector.relation(view)).isEqualTo(ProjectionResult.APPLIED);
        assertThat(store.relation.relationType()).isEqualTo("CONTRIBUTES_TO");
        assertThat(store.relation.scoreKind()).isEqualTo("POLICY_SUPPORT_SCORE");
        assertThat(store.relation.supportScore()).isEqualTo(0.73);
        assertThat(store.relation.mediation()).isEqualTo("UNKNOWN");
    }

    @Test
    void projectsExplicitMediationWithoutChangingTheCausalOperator() {
        var base = relation("CONTRIBUTES_TO", "ACTIVE", 2);
        var mediated = new EventRelationView(
                base.relationId(),
                base.relationVersion(),
                base.hypothesisId(),
                base.sourceEventId(),
                base.targetEventId(),
                base.relationType(),
                base.status(),
                base.decisionId(),
                base.decisionVersion(),
                base.analysisId(),
                base.supportScore(),
                base.scoreKind(),
                base.scoringPolicyVersion(),
                base.decisionPolicyVersion(),
                base.validFrom(),
                base.validUntil(),
                base.supersedesVersion(),
                base.evidenceLevel(),
                base.finalVerdictVersion(),
                "MEDIATED");

        projector.relation(mediated);

        assertThat(store.relation.relationType()).isEqualTo("CONTRIBUTES_TO");
        assertThat(store.relation.mediation()).isEqualTo("MEDIATED");
    }

    @Test
    void revokedRelationRemovesEdgeInsteadOfProjectingIt() {
        var view = relation("CAUSES", "REVOKED", 3);

        assertThat(projector.relation(view)).isEqualTo(ProjectionResult.REMOVED);
        assertThat(store.removed).isEqualTo(view.relationId());
        assertThat(store.relation).isNull();
    }

    @Test
    void fingerprintIsStableWhenReaderLaterReportsVersionAsSuperseded() {
        var active = relation("CAUSES", "ACTIVE", 1);
        var superseded = new EventRelationView(
                active.relationId(),
                active.relationVersion(),
                active.hypothesisId(),
                active.sourceEventId(),
                active.targetEventId(),
                active.relationType(),
                "SUPERSEDED",
                active.decisionId(),
                active.decisionVersion(),
                active.analysisId(),
                active.supportScore(),
                active.scoreKind(),
                active.scoringPolicyVersion(),
                active.decisionPolicyVersion(),
                active.validFrom(),
                active.validUntil(),
                active.supersedesVersion());

        assertThat(ProjectGraphChanges.fingerprint(superseded)).isEqualTo(ProjectGraphChanges.fingerprint(active));
    }

    @Test
    void rejectsUnknownDynamicRelationshipTypeBeforeStore() {
        assertThatThrownBy(() -> projector.relation(relation("TRIGGERS", "ACTIVE", 1)))
                .isInstanceOf(GraphProjectionContractException.class)
                .hasMessageContaining("unsupported relation type");
        assertThat(store.relation).isNull();
    }

    @Test
    void forwardsEventSnapshotWithoutChangingFingerprint() {
        var id = UUID.randomUUID();
        var snapshot = new EventGraphSnapshot(
                new EventGraphSnapshot.EventNode(
                        id,
                        "MARKET_MOVEMENT",
                        "OCCURRED",
                        Instant.parse("2026-01-01T00:00:00Z"),
                        null,
                        "DAY",
                        null,
                        null,
                        2,
                        4),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                7,
                "a".repeat(64));

        projector.event(snapshot);

        assertThat(store.event).isSameAs(snapshot);
    }

    private static EventRelationView relation(String type, String status, long version) {
        return new EventRelationView(
                UUID.fromString("00000000-0000-0000-0000-000000000010"),
                version,
                UUID.fromString("00000000-0000-0000-0000-000000000011"),
                UUID.fromString("00000000-0000-0000-0000-000000000012"),
                UUID.fromString("00000000-0000-0000-0000-000000000013"),
                type,
                status,
                UUID.fromString("00000000-0000-0000-0000-000000000014"),
                5,
                UUID.fromString("00000000-0000-0000-0000-000000000015"),
                0.73,
                "POLICY_SUPPORT_SCORE",
                "score-v1",
                "decision-v1",
                Instant.parse("2026-01-02T00:00:00Z"),
                "ACTIVE".equals(status) ? null : Instant.parse("2026-01-03T00:00:00Z"),
                version - 1);
    }

    private static final class RecordingStore implements GraphProjectionStore {
        HypothesisProjection hypothesis;

        @Override
        public ProjectionResult projectHypothesis(HypothesisProjection value) {
            hypothesis = value;
            return ProjectionResult.APPLIED;
        }

        EventGraphSnapshot event;
        RelationProjection relation;
        UUID removed;

        @Override
        public void ensureSchema() {}

        @Override
        public ProjectionResult projectEvent(EventGraphSnapshot snapshot) {
            event = snapshot;
            return ProjectionResult.APPLIED;
        }

        @Override
        public ProjectionResult projectRelation(RelationProjection value) {
            relation = value;
            return ProjectionResult.APPLIED;
        }

        @Override
        public ProjectionResult removeRelation(UUID id, long version, String fingerprint) {
            removed = id;
            return ProjectionResult.REMOVED;
        }

        @Override
        public void clearOwnedSubgraph() {}

        @Override
        public OwnedCounts countOwned() {
            return new OwnedCounts(0, 0);
        }
    }
}
