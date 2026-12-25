package dev.vlfors.chainnews.graph.internal.application.port;

import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectionResult;
import dev.vlfors.chainnews.graph.internal.application.projection.RelationProjection;
import dev.vlfors.chainnews.graph.internal.application.projection.MediatedPathProjection;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.Optional;

public interface GraphProjectionStore {
    void ensureSchema();

    ProjectionResult projectEvent(EventGraphSnapshot snapshot);

    default ProjectionResult retireEvent(UUID eventId, long snapshotVersion, String fingerprint) {
        throw new UnsupportedOperationException("Event retirement is not implemented by this store");
    }

    ProjectionResult projectRelation(RelationProjection relation);

    default ProjectionResult projectPath(MediatedPathProjection path) {
        throw new UnsupportedOperationException("Mediated path projection is not implemented by this store");
    }

    default ProjectionResult projectHypothesis(HypothesisProjection hypothesis) {
        throw new UnsupportedOperationException("Causal hypothesis projection is not implemented by this store");
    }

    ProjectionResult removeRelation(UUID relationId, long relationVersion, String fingerprint);

    default ProjectionResult removePath(UUID pathId, long pathVersion, String fingerprint) {
        throw new UnsupportedOperationException("Mediated path removal is not implemented by this store");
    }

    void clearOwnedSubgraph();

    /** Owned Event nodes and causal edges between owned Events, for rebuild invariant checks. */
    OwnedCounts countOwned();

    /** Stable fingerprints of the owned Event and causal-relation projection, when supported. */
    default Optional<OwnedFingerprints> fingerprintOwned() {
        return Optional.empty();
    }

    default long countMediatedPaths() {
        return 0;
    }

    default Optional<String> fingerprintMediatedPaths() {
        return Optional.empty();
    }

    record OwnedCounts(long events, long causalRelations, long nodes, long edges, long hypotheses) {
        public OwnedCounts(long events, long causalRelations) {
            this(events, causalRelations, events, causalRelations, 0);
        }

        public OwnedCounts(long events, long causalRelations, long nodes, long edges) {
            this(events, causalRelations, nodes, edges, 0);
        }
    }
    /**
     * One current hypothesis snapshot. {@code sourceEventId} and {@code targetEventId} exist only to attach
     * {@code SOURCE_OF} and {@code TARGETS}; they are not stored on the node. {@code claimQuotes} are the
     * current article claims for this direction, stored as parallel {@code claimQuotes}/{@code claimArticleIds}.
     */
    record HypothesisProjection(
            UUID lastReviewId,
            UUID hypothesisId,
            UUID candidateId,
            UUID sourceEventId,
            UUID targetEventId,
            String origin,
            boolean active,
            long hypothesisVersion,
            String inputFingerprint,
            String analysisConclusion,
            String status,
            String llmOutcome,
            String decisionOutcome,
            String recommendedType,
            String acceptedType,
            String tier,
            String model,
            Double confidence,
            long reviewCount,
            List<String> escalationReasonCodes,
            List<String> decisionReasonCodes,
            List<String> hardBlockCodes,
            Instant reviewedAt,
            List<ClaimQuote> claimQuotes) {
        public HypothesisProjection {
            claimQuotes = List.copyOf(claimQuotes);
            escalationReasonCodes = List.copyOf(escalationReasonCodes);
            decisionReasonCodes = List.copyOf(decisionReasonCodes);
            hardBlockCodes = List.copyOf(hardBlockCodes);
        }
    }
    /** Verbatim quote (at most 400 characters) of one article claim and the article that makes it. */
    record ClaimQuote(UUID articleId, String quote) {
        public ClaimQuote {
            Objects.requireNonNull(articleId, "articleId");
            Objects.requireNonNull(quote, "quote");
        }
    }

    record OwnedFingerprints(String events, String causalRelations) {}
}
