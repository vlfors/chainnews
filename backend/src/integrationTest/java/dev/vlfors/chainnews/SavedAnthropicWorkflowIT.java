package dev.vlfors.chainnews;

import dev.vlfors.chainnews.candidates.targetsets.CandidateOpenHypothesisChanged;
import dev.vlfors.chainnews.causality.analysisresults.CausalEndpointSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisLedger;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.OpenCausalDecisionReader;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchInput;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchOutput;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisSettings;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalyzerDescriptor;
import dev.vlfors.chainnews.causality.internal.application.analysis.HydrateOpenCandidate;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelRoute;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessOpenHypothesisWork;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCall;
import dev.vlfors.chainnews.causality.internal.application.analysis.RelationAnalyzer;
import dev.vlfors.chainnews.causality.internal.application.port.OpenCandidateHydrationStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenCandidateIntakeStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisWorkStore;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointReference;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.neo4j.driver.Driver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(
        properties = {
            "chainnews.test.external-stack=false",
            "chainnews.causality.enabled=false",
            "chainnews.causality.mediated-path-orchestration.enabled=false",
            "chainnews.causality.adjudication-enabled=true",
            "chainnews.causality.terra-model-route=offline-terra",
            "chainnews.causality.sol-model-route=offline-sol",
            "chainnews.causality.adjudication-shadow-mode=false",
            "chainnews.causality.adjudication-production-edges-enabled=true",
            "chainnews.ingestion.outbox.enabled=true"
        })
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class SavedAnthropicWorkflowIT {
    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private CausalHypothesisLedger ledger;

    @Autowired
    private GraphProjectionStore graph;

    @Autowired
    private Driver neo4j;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private OpenHypothesisWorkStore analysisWork;

    @Autowired
    private OpenCausalDecisionReader decisions;

    @Autowired
    private OpenCandidateIntakeStore intake;

    @Autowired
    private OpenCandidateHydrationStore hydration;

    @Test
    void syntheticAssessmentFlowsThroughWorkerOutboxAndGraphConsumers() throws Exception {
        var now = Instant.now();
        CausalHypothesisSnapshot snapshot;
        CausalAssessment recorded;
        try (var resource = getClass().getResourceAsStream("/synthetic-release-assessment.json")) {
            var fixture = json.readTree(Objects.requireNonNull(resource));
            snapshot = json.treeToValue(fixture.required("hypothesis"), CausalHypothesisSnapshot.class);
            recorded = json.treeToValue(fixture.required("assessment"), CausalAssessment.class);
        }
        var claimId = snapshot.proposition().materialFingerprint();
        var source = endpointReference(snapshot.source());
        var target = endpointReference(snapshot.target());
        var candidate = new CandidateOpenHypothesisChanged(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                snapshot.sourceClaimIds().iterator().next(),
                CandidateOpenHypothesisChanged.Status.ACTIVE,
                source,
                target,
                snapshot.materialFingerprint(),
                snapshot.hypothesisVersion(),
                snapshot.initialOrigin(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                now,
                CandidateOpenHypothesisChanged.CURRENT_SCHEMA_VERSION);
        assertThat(intake.apply(candidate)).isEqualTo(OpenCandidateIntakeStore.Outcome.APPLIED);
        var hydrator = new HydrateOpenCandidate(
                hydration,
                claimed -> {
                    assertThat(claimed.candidateId()).isEqualTo(candidate.candidateId());
                    assertThat(claimed.source()).isEqualTo(source);
                    assertThat(claimed.target()).isEqualTo(target);
                    return snapshot;
                },
                ledger,
                Instant::now,
                Duration.ofMinutes(1),
                Duration.ofSeconds(1),
                2);
        var result = hydrator.runOnce();
        assertThat(result)
                .as(
                        "candidate intake state: %s",
                        jdbc.sql("""
                SELECT processing_state || ':' || coalesce(last_error_code, '')
                FROM causal_open_candidate_intake WHERE candidate_id=:id
                """)
                                .param("id", candidate.candidateId())
                                .query(String.class)
                                .single())
                .isEqualTo(HydrateOpenCandidate.Outcome.REGISTERED);
        graph.ensureSchema();
        graph.projectEvent(graphEvent(snapshot.source().eventId(), 1));
        graph.projectEvent(graphEvent(snapshot.target().eventId(), 1));

        var analyzer = new RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput>() {
            @Override
            public AnalyzerDescriptor descriptor() {
                return new AnalyzerDescriptor("recorded-assessment", "v1", Map.of());
            }

            @Override
            public AnalysisBatchOutput analyze(AnalysisBatchInput input) {
                var claims = input.evidence().stream()
                        .filter(item -> "RELATION_CLAIM".equals(item.kind()))
                        .toList();
                assertThat(claims)
                        .singleElement()
                        .satisfies(claim -> assertThat(claim.statement())
                                .isEqualTo(snapshot.proposition().content()));
                var assessment = recorded.mapEvidence(
                        id -> claimId.equals(id) ? claims.getFirst().ref() : null);
                var hash = ValidationFingerprint.sha256(input.batchId().toString());
                return new AnalysisBatchOutput(
                        List.of(new AnalysisBatchOutput.OutputGroup(
                                "g1",
                                List.of(new AnalysisBatchOutput.OutputPair("c1", assessment)),
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of())),
                        List.of(),
                        new ProviderCall(
                                "recorded-assessment",
                                "offline",
                                ModelRoute.STANDARD,
                                0,
                                0,
                                0L,
                                0,
                                "stop",
                                hash,
                                hash,
                                false,
                                "{}"));
            }
        };
        var analysisAvailableAt = jdbc.sql("""
                SELECT available_at FROM causal_open_hypothesis_work
                WHERE hypothesis_id=:id AND hypothesis_version=:version AND action='ANALYZE'
                """)
                .param("id", snapshot.hypothesisId())
                .param("version", snapshot.hypothesisVersion())
                .query(OffsetDateTime.class)
                .single()
                .toInstant();
        await().atMost(Duration.ofSeconds(10)).until(() -> !Instant.now().isBefore(analysisAvailableAt));
        var worker = new ProcessOpenHypothesisWork(
                analysisWork,
                analyzer,
                analysisSettings(),
                Instant::now,
                Duration.ofMinutes(1),
                Duration.ofSeconds(1),
                2);
        var analysis = worker.runOnce();
        assertThat(analysis.outcome())
                .as(
                        "worker state: %s",
                        jdbc.sql("""
                SELECT status || ':' || coalesce(last_error_code, completion_code, '')
                FROM causal_open_hypothesis_work WHERE hypothesis_id=:id AND action='ANALYZE'
                """)
                                .param("id", snapshot.hypothesisId())
                                .query(String.class)
                                .single())
                .isEqualTo(ProcessOpenHypothesisWork.Outcome.COMPLETED);
        var analysisId = openAnalysisId(snapshot);
        assertThat(decisions.find(analysisId).orElseThrow().authoritativeTier()).isEqualTo("LUNA");
        assertThat(jdbc.sql("SELECT count(*) FROM causal_open_model_review_work WHERE analysis_id=:id")
                        .param("id", analysisId)
                        .query(Long.class)
                        .single())
                .isZero();

        await().atMost(Duration.ofSeconds(35)).untilAsserted(() -> {
            var relationId = jdbc.sql(
                            "SELECT relation_id FROM event_relations WHERE analysis_id=:id AND status='ACTIVE'")
                    .param("id", analysisId)
                    .query(UUID.class)
                    .optional();
            assertThat(relationId).isPresent();
            assertThat(graphEdgeCount(relationId.orElseThrow())).isOne();
        });
    }

    private static CausalEndpointReference endpointReference(CausalEndpointSnapshot endpoint) {
        return new CausalEndpointReference(
                endpoint.endpointId(),
                CausalEndpointReference.Kind.EVENT,
                endpoint.mentionIds(),
                endpoint.eventId(),
                endpoint.sourceRevision(),
                endpoint.materialFingerprint());
    }

    private UUID openAnalysisId(CausalHypothesisSnapshot snapshot) {
        return jdbc.sql("SELECT analysis_id FROM causal_open_hypothesis_assessments WHERE hypothesis_id=:id")
                .param("id", snapshot.hypothesisId())
                .query(UUID.class)
                .single();
    }

    private static AnalysisSettings analysisSettings() {
        var settings = Mockito.mock(AnalysisSettings.class);
        Mockito.when(settings.standardEvidencePerEvent()).thenReturn(4);
        Mockito.when(settings.maxMechanismSteps()).thenReturn(6);
        Mockito.when(settings.maxAlternativeCauses()).thenReturn(3);
        Mockito.when(settings.maxTextChars()).thenReturn(400);
        return settings;
    }

    private long graphEdgeCount(UUID relationId) {
        try (var session = neo4j.session()) {
            return session.run(
                            "MATCH ()-[r]->() WHERE r.relationId=$id RETURN count(r) AS count",
                            Map.of("id", relationId.toString()))
                    .single()
                    .get("count")
                    .asLong();
        }
    }

    private static EventGraphSnapshot graphEvent(UUID eventId, long version) {
        return new EventGraphSnapshot(
                new EventGraphSnapshot.EventNode(
                        eventId, "MARKET_MOVEMENT", "OCCURRED", null, null, "UNKNOWN", null, null, version, version),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                version,
                ValidationFingerprint.sha256("event|" + eventId));
    }
}
