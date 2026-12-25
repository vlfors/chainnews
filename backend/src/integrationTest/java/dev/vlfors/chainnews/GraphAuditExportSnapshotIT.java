package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewRequestStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewStore;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.causality.modelreviews.CausalModelReviewExport;
import dev.vlfors.chainnews.validation.hypotheses.RelationHypothesisExport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class GraphAuditExportSnapshotIT {
    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

    @Autowired
    RelationHypothesisExport hypotheses;

    @Autowired
    CausalModelReviewExport reviews;

    @Autowired
    CausalModelReviewRequestStore requests;

    @Autowired
    CausalModelReviewStore reviewStore;

    @Autowired
    JdbcClient jdbc;

    @Test
    void pagesRemainOnTheOpenedSnapshotWhileLaterRowsStayForKafkaReplay() {
        var beforeHypothesis = UUID.randomUUID();
        var afterHypothesis = UUID.randomUUID();
        insertHypothesis(beforeHypothesis);
        insertReview(beforeHypothesis, "a");
        var hypothesisSnapshot = hypotheses.open();
        var reviewSnapshot = reviews.open();
        try {
            insertHypothesis(afterHypothesis);
            insertReview(afterHypothesis, "b");

            assertThat(hypothesisIds(hypothesisSnapshot.exportId()))
                    .contains(beforeHypothesis)
                    .doesNotContain(afterHypothesis);
            assertThat(reviewIds(reviewSnapshot.exportId()))
                    .contains(beforeHypothesis)
                    .doesNotContain(afterHypothesis);
            assertThat(reviews.findInSnapshot(reviewSnapshot.exportId(), List.of(afterHypothesis, beforeHypothesis)))
                    .containsOnlyKeys(beforeHypothesis);
        } finally {
            reviews.close(reviewSnapshot.exportId());
            hypotheses.close(hypothesisSnapshot.exportId());
        }
        assertThat(hypotheses.latest())
                .extracting(RelationHypothesisExport.Item::hypothesisId)
                .contains(afterHypothesis);
        assertThat(reviews.latest())
                .extracting(CausalModelReviewExport.Item::hypothesisId)
                .contains(afterHypothesis);
    }

    private List<UUID> hypothesisIds(String exportId) {
        var result = new ArrayList<UUID>();
        String cursor = null;
        do {
            var page = hypotheses.read(exportId, cursor, 1);
            result.addAll(page.items().stream()
                    .map(RelationHypothesisExport.Item::hypothesisId)
                    .toList());
            cursor = page.nextCursor();
        } while (cursor != null);
        return result;
    }

    private List<UUID> reviewIds(String exportId) {
        var result = new ArrayList<UUID>();
        String cursor = null;
        do {
            var page = reviews.read(exportId, cursor, 1);
            result.addAll(page.items().stream()
                    .map(CausalModelReviewExport.Item::hypothesisId)
                    .toList());
            cursor = page.nextCursor();
        } while (cursor != null);
        return result;
    }

    private void insertHypothesis(UUID id) {
        jdbc.sql("""
                INSERT INTO relation_hypotheses (hypothesis_id, source_event_id, target_event_id, relation_family,
                    status, revision, latest_decision_version, latest_target_generation, created_at, updated_at)
                VALUES (:id, :source, :target, 'INFLUENCE', 'DEFERRED', 1, 0, 1, :at, :at)
                """)
                .param("id", id)
                .param("source", UUID.randomUUID())
                .param("target", UUID.randomUUID())
                .param("at", NOW.atOffset(ZoneOffset.UTC))
                .update();
    }

    private void insertReview(UUID hypothesisId, String seed) {
        var analysis = UUID.randomUUID();
        var candidate = UUID.randomUUID();
        var request = new ModelReviewRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                hypothesisId,
                analysis,
                candidate,
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                fingerprint(seed),
                CausalModelTier.TERRA,
                List.of("TEMPORAL_INDETERMINATE"),
                NOW);
        requests.register(request, "{\"verdict\":\"DEFER\"}", false);
        reviewStore.record(new CausalModelReview(
                UUID.randomUUID(),
                hypothesisId,
                candidate,
                analysis,
                null,
                CausalModelTier.TERRA,
                "terra",
                "adjudication-v2",
                "causal-model-review-v2",
                fingerprint(seed),
                CausalModelReviewOutcome.LLM_UNRESOLVED,
                null,
                0.5,
                request.escalationReasonCodes(),
                List.of("MODEL_REVIEWED"),
                List.of(),
                List.of("evidence-1"),
                "TEMPORAL_CONFIRMED",
                "PARTIALLY_GROUNDED",
                "COMPARABLE",
                "Snapshot test.",
                NOW));
    }

    private static String fingerprint(String seed) {
        return (seed + "0".repeat(64)).substring(0, 64);
    }
}
