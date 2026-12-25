package dev.vlfors.chainnews.graph.internal.application.projection;

import dev.vlfors.chainnews.causality.modelreviews.CausalModelReviewExport;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore.ClaimQuote;
import dev.vlfors.chainnews.validation.hypotheses.RelationHypothesisExport;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class HypothesisSnapshotsTest {
    private static final UUID HYPOTHESIS = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID CANDIDATE = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID SOURCE = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID TARGET = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final Instant REVIEWED = Instant.parse("2026-05-01T00:00:00Z");

    @Test
    void policyWithoutReviewKeepsDecisionFieldsAndLeavesModelEmpty() {
        var snapshot = HypothesisSnapshots.assemble(hypothesis("DEFERRED", "DEFER", null), null);

        assertThat(snapshot.status()).isEqualTo("DEFERRED");
        assertThat(snapshot.decisionOutcome()).isEqualTo("DEFER");
        assertThat(snapshot.llmOutcome()).isNull();
        assertThat(snapshot.tier()).isNull();
        assertThat(snapshot.model()).isNull();
        assertThat(snapshot.confidence()).isNull();
        assertThat(snapshot.reviewCount()).isZero();
        assertThat(snapshot.lastReviewId()).isNull();
        assertThat(snapshot.origin()).isEqualTo("ARTICLE_CLAIM");
        assertThat(snapshot.active()).isFalse();
        assertThat(snapshot.hypothesisVersion()).isEqualTo(3);
        assertThat(snapshot.analysisConclusion()).isEqualTo("UNDETERMINED");
        assertThat(snapshot.claimQuotes()).isEmpty();
    }

    @Test
    void carriesTheArticleClaimQuotesOfTheHypothesisDirection() {
        var article = UUID.randomUUID();
        var quote = new ClaimQuote(article, "Oil fell, pushing yields lower");

        var snapshot = HypothesisSnapshots.assemble(
                hypothesis("ACCEPTED", "ACCEPT", "CAUSES"), review("TERRA", "LLM_ACCEPT", false), List.of(quote));

        assertThat(snapshot.claimQuotes()).containsExactly(quote);
        assertThat(snapshot.status()).isEqualTo("ACCEPTED");
    }

    @Test
    void reviewKeepsDecisionFieldsAndAddsTheLatestModelResult() {
        var snapshot = HypothesisSnapshots.assemble(
                hypothesis("ACCEPTED", "ACCEPT", "CAUSES"), review("SOL", "LLM_ACCEPT", false));

        assertThat(snapshot.status()).isEqualTo("ACCEPTED");
        assertThat(snapshot.decisionOutcome()).isEqualTo("ACCEPT");
        assertThat(snapshot.acceptedType()).isEqualTo("CAUSES");
        assertThat(snapshot.recommendedType()).isEqualTo("CONTRIBUTES_TO");
        assertThat(snapshot.llmOutcome()).isEqualTo("LLM_ACCEPT");
        assertThat(snapshot.tier()).isEqualTo("SOL");
        assertThat(snapshot.reviewCount()).isEqualTo(3);
        assertThat(snapshot.escalationReasonCodes()).containsExactly("TEMPORAL_INDETERMINATE");
    }

    @Test
    void pendingSolChangesOnlyTheAggregatedStatus() {
        var snapshot = HypothesisSnapshots.assemble(
                hypothesis("DEFERRED", "DEFER", null), review("TERRA", "LLM_UNRESOLVED", true));

        assertThat(snapshot.status()).isEqualTo("PENDING_SOL");
        assertThat(snapshot.decisionOutcome()).isEqualTo("DEFER");
        assertThat(snapshot.llmOutcome()).isEqualTo("LLM_UNRESOLVED");
        assertThat(snapshot.tier()).isEqualTo("TERRA");
    }

    @Test
    void technicalBlockRemainsAReviewOutcome() {
        var snapshot = HypothesisSnapshots.assemble(
                hypothesis("DEFERRED", "DEFER", null), review("LUNA", "TECHNICAL_BLOCKED", false));

        assertThat(snapshot.status()).isEqualTo("DEFERRED");
        assertThat(snapshot.llmOutcome()).isEqualTo("TECHNICAL_BLOCKED");
        assertThat(snapshot.tier()).isEqualTo("LUNA");
        assertThat(snapshot.hardBlockCodes()).containsExactly("MISSING_GROUNDED_CONTEXT");
    }

    private static RelationHypothesisExport.Item hypothesis(String status, String outcome, String accepted) {
        return new RelationHypothesisExport.Item(
                HYPOTHESIS,
                CANDIDATE,
                SOURCE,
                TARGET,
                "ARTICLE_CLAIM",
                false,
                3,
                "a".repeat(64),
                "UNDETERMINED",
                UUID.randomUUID(),
                2,
                status,
                outcome,
                "POLICY",
                List.of("UNDETERMINED_REQUIRES_REVIEW"),
                "CONTRIBUTES_TO",
                accepted,
                REVIEWED);
    }

    private static CausalModelReviewExport.Item review(String tier, String outcome, boolean pendingSol) {
        return new CausalModelReviewExport.Item(
                UUID.randomUUID(),
                HYPOTHESIS,
                CANDIDATE,
                SOURCE,
                TARGET,
                tier,
                tier.toLowerCase() + "-model",
                "b".repeat(64),
                3,
                outcome,
                "CAUSES",
                0.8,
                List.of("TEMPORAL_INDETERMINATE"),
                List.of("MODEL_REVIEWED"),
                "TECHNICAL_BLOCKED".equals(outcome) ? List.of("MISSING_GROUNDED_CONTEXT") : List.of(),
                List.of("evidence-1"),
                "TEMPORAL_CONFIRMED",
                "PARTIALLY_GROUNDED",
                "COMPARABLE",
                "stays in PostgreSQL",
                REVIEWED,
                pendingSol);
    }
}
