package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisResultReader;
import dev.vlfors.chainnews.causality.internal.domain.AnalysisResult;
import dev.vlfors.chainnews.causality.internal.domain.EventFacts;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Serves the exact immutable result row as the public detail. Rows of contract v1 are exposed
 * with their header only, so a consumer can classify them as unsupported.
 */
@Repository
class JdbcCausalAnalysisResultReader implements CausalAnalysisResultReader {
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    JdbcCausalAnalysisResultReader(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean stillCurrent(CausalAnalysisDetail detail) {
        var current = jdbc.sql("""
                SELECT current_generation FROM causal_target_state WHERE target_event_id = :target
                """)
                .param("target", detail.targetEventId())
                .query(Long.class)
                .optional();
        return current.isEmpty() || current.orElseThrow() <= detail.targetGeneration();
    }

    @Override
    public Optional<CausalAnalysisDetail> findByAnalysisId(UUID analysisId) {
        return jdbc.sql("""
                SELECT res.contract_version, res.result::text AS result, res.analysis_id, res.batch_id, res.group_id,
                    res.candidate_id, res.candidate_lifecycle_version, res.evaluation_fingerprint, res.source_event_id,
                    res.target_event_id, res.analysis_version, res.group_input_fingerprint, res.input_fingerprint,
                    res.quality_status, res.completed_at, grp.run_id, grp.target_generation
                FROM causal_analysis_results res JOIN causal_target_groups grp ON grp.group_id = res.group_id
                WHERE res.analysis_id = :analysisId
                """)
                .param("analysisId", analysisId)
                .query((row, n) -> row.getInt("contract_version") == 2
                        ? detail(objectMapper.readValue(row.getString("result"), AnalysisResult.class))
                        : new CausalAnalysisDetail(
                                row.getInt("contract_version"),
                                row.getObject("analysis_id", UUID.class),
                                row.getObject("batch_id", UUID.class),
                                row.getObject("group_id", UUID.class),
                                null,
                                null,
                                row.getObject("candidate_id", UUID.class),
                                row.getLong("candidate_lifecycle_version"),
                                row.getString("evaluation_fingerprint").strip(),
                                row.getObject("run_id", UUID.class),
                                row.getLong("target_generation"),
                                row.getObject("source_event_id", UUID.class),
                                row.getObject("target_event_id", UUID.class),
                                null,
                                null,
                                row.getString("analysis_version"),
                                row.getString("group_input_fingerprint").strip(),
                                row.getString("input_fingerprint").strip(),
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                row.getString("quality_status"),
                                null,
                                null,
                                row.getObject("completed_at", OffsetDateTime.class)
                                        .toInstant(),
                                null,
                                null,
                                List.of()))
                .optional();
    }

    static CausalAnalysisDetail detail(AnalysisResult result) {
        var assessment = result.assessment();
        var temporal = result.temporal();
        var analyzer = result.analyzer();
        var catalog = result.evidenceCatalog().stream()
                .map(item -> {
                    var versions = item.eventId().equals(result.sourceEventId()) ? result.source() : result.target();
                    var claim = item.claim();
                    return new CausalAnalysisDetail.CatalogEvidence(
                            item.eventId(),
                            item.evidenceId(),
                            item.mentionId(),
                            item.articleId(),
                            item.publisher(),
                            item.provenanceFingerprint(),
                            versions.membershipVersion(),
                            versions.evidenceBaseline(),
                            item.publishedAt(),
                            item.statement(),
                            item.kind(),
                            claim == null ? null : claim.claimId(),
                            claim == null ? null : claim.causeEventId(),
                            claim == null ? null : claim.effectEventId(),
                            claim == null ? null : claim.kind(),
                            claim == null ? null : claim.hedged(),
                            claim == null ? null : claim.bindingState(),
                            claim == null ? null : claim.canonicalEvidence(),
                            claim == null ? null : claim.authorPresentsAsExplanation(),
                            claim == null ? null : claim.polarity());
                })
                .toList();
        return new CausalAnalysisDetail(
                result.contractVersion(),
                result.analysisId(),
                result.batchId(),
                result.groupId(),
                result.hypothesisId(),
                AnalysisResult.RELATION_FAMILY,
                result.candidateId(),
                result.candidateLifecycleVersion(),
                result.evaluationFingerprint(),
                result.runId(),
                result.targetGeneration(),
                result.sourceEventId(),
                result.targetEventId(),
                snapshot(result.sourceFacts(), result.source()),
                snapshot(result.targetFacts(), result.target()),
                result.analysisVersion(),
                result.groupInputFingerprint(),
                result.inputFingerprint(),
                result.contextFingerprint(),
                new CausalAnalysisDetail.Temporal(
                        temporal.relation().name(),
                        temporal.plausibility().name(),
                        temporal.gapSeconds(),
                        temporal.reasonCodes(),
                        temporal.temporalPolicyVersion()),
                assessment.recommendedRelationType() == null
                        ? null
                        : assessment.recommendedRelationType().name(),
                assessment.conclusion().name(),
                assessment.reasonCodes(),
                assessment.confidence(),
                assessment.mechanismChain().stream()
                        .map(step -> new CausalAnalysisDetail.MechanismStep(
                                step.sequence(),
                                step.stepRef(),
                                step.causeRef(),
                                step.effectRef(),
                                step.change(),
                                step.evidenceIds(),
                                step.support().name(),
                                step.uncertainties()))
                        .toList(),
                assessment.evidenceLinks().stream()
                        .map(link -> new CausalAnalysisDetail.EvidenceLink(
                                link.evidenceId(),
                                link.evidenceRole().name(),
                                link.position().name(),
                                link.targetKind().name(),
                                link.targetRef(),
                                link.assertionMode().name(),
                                link.strength().name(),
                                link.rationale()))
                        .toList(),
                assessment.alternativeCauses().stream()
                        .map(alternative -> new CausalAnalysisDetail.AlternativeCause(
                                alternative.description(),
                                alternative.evidenceIds(),
                                alternative.relativePlausibility().name()))
                        .toList(),
                assessment.assumptions(),
                assessment.uncertaintyCodes(),
                assessment.uncertainties(),
                assessment.rationale(),
                catalog,
                result.qualityStatus().name(),
                new CausalAnalysisDetail.Analyzer(
                        analyzer.analyzerVersion(),
                        analyzer.promptVersion(),
                        analyzer.schemaVersion(),
                        analyzer.route(),
                        analyzer.provider(),
                        analyzer.model()),
                result.reusedFromAnalysisId(),
                result.completedAt(),
                result.correlationId(),
                result.causationId(),
                result.retrievedMechanisms().stream()
                        .map(path -> new CausalAnalysisDetail.RetrievedMechanism(
                                path.intermediateEventIds(), path.evidenceIds(), path.retrievalRank()))
                        .toList());
    }

    private static CausalAnalysisDetail.EventSnapshot snapshot(
            EventFacts facts, AnalysisResult.EventVersions versions) {
        var time = facts.time();
        return new CausalAnalysisDetail.EventSnapshot(
                facts.eventId(),
                facts.factsVersion(),
                facts.factsFingerprint(),
                facts.eventType(),
                time.start(),
                time.endExclusive(),
                time.granularity().name(),
                time.lifecycle().name(),
                versions.requestedMembershipVersion(),
                versions.membershipVersion(),
                versions.evidenceSetFingerprint(),
                versions.evidenceBaseline());
    }
}
