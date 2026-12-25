package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.analysisresults.OpenCausalDecisionReader;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewVerdict;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

@Repository
class JdbcOpenCausalDecisionReader implements OpenCausalDecisionReader {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    JdbcOpenCausalDecisionReader(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Decision> find(UUID analysisId) {
        return jdbc.sql("""
                SELECT decision.*, assessment.dossier::text AS dossier, review.review_id,
                       review.verdict::text AS verdict,
                       EXISTS (SELECT 1 FROM causal_open_hypothesis_current current
                           JOIN causal_open_candidate_intake intake
                             ON intake.hypothesis_id=current.hypothesis_id
                           WHERE current.hypothesis_id=decision.hypothesis_id
                             AND current.hypothesis_version=assessment.hypothesis_version
                             AND intake.status='ACTIVE' AND intake.processing_state='REGISTERED') AS current_input
                FROM causal_open_decisions decision
                JOIN causal_open_hypothesis_assessments assessment ON assessment.analysis_id=decision.analysis_id
                LEFT JOIN causal_open_model_reviews review ON review.analysis_id=decision.analysis_id
                    AND review.tier=decision.authoritative_tier
                WHERE decision.analysis_id=:analysis
                """)
                .param("analysis", analysisId)
                .query((row, number) -> {
                    var dossier = json.readValue(row.getString("dossier"), PropositionAwareDossier.class);
                    var tier = row.getString("authoritative_tier");
                    var finalVerdict = "LUNA".equals(tier)
                            ? json.readValue(row.getString("luna_verdict"), FinalAdjudication.class)
                            : json.readValue(row.getString("verdict"), ModelReviewVerdict.class)
                                    .finalAdjudication();
                    if (finalVerdict == null)
                        throw new IllegalStateException("open decision has no final adjudication");
                    var alternatives = finalVerdict.alternatives().stream()
                            .flatMap(item -> item.evidenceIds().stream())
                            .distinct()
                            .sorted()
                            .toList();
                    var supporting = Stream.concat(
                                    finalVerdict.caseEvidenceIds().stream(),
                                    finalVerdict.directionEvidenceIds().stream())
                            .distinct()
                            .sorted()
                            .toList();
                    return new Decision(
                            row.getObject("analysis_id", UUID.class),
                            row.getObject("hypothesis_id", UUID.class),
                            tier,
                            row.getString("outcome"),
                            row.getString("relation_type"),
                            row.getBoolean("publishable"),
                            row.getString("publication_reason"),
                            row.getBoolean("current_input"),
                            dossier,
                            new Adjudication(
                                    row.getObject("review_id", UUID.class),
                                    FinalAdjudication.CONTRACT_VERSION,
                                    finalVerdict.evidenceLevel().name(),
                                    finalVerdict.direction().name(),
                                    finalVerdict.directionEvidenceIds(),
                                    supporting,
                                    finalVerdict.counterEvidenceIds(),
                                    alternatives,
                                    finalVerdict.temporalAssessment().name()),
                            row.getObject("decided_at", OffsetDateTime.class).toInstant());
                })
                .optional();
    }
}
