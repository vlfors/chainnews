package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.TestcontainersConfiguration;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessModelReview;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewPublisher;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewRequestStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTransactions;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * RC-11.4 fault injection: the worker dies or the database fails at each boundary between claim, provider
 * response, append-only review, outbox and work completion. A restart must never pay for a second provider call,
 * publish a verdict that differs from the persisted review, or lose the outbox notification.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CausalModelReviewFaultIT {
    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final String ACCEPT = """
            {"outcome":"LLM_ACCEPT","relationType":"CONTRIBUTES_TO","confidence":0.8,"reasonCodes":["MECHANISM_GROUNDED"],\
            "evidenceIds":["evidence"],"temporalBasis":"COMPATIBLE","mechanismStatus":"FULLY_GROUNDED",\
            "alternativeCauseAssessment":"LOWER","rationale":"The article states the mechanism."}""";

    @Autowired
    CausalModelReviewWorkStore work;

    @Autowired
    CausalModelReviewStore reviews;

    @Autowired
    CausalModelReviewPublisher publisher;

    @Autowired
    CausalModelReviewRequestStore requests;

    @Autowired
    CausalModelReviewCallStore calls;

    @Autowired
    CausalityTransactions transactions;

    @Autowired
    CausalityTelemetry telemetry;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    JdbcClient jdbc;

    private final AtomicReference<Instant> now = new AtomicReference<>();
    private final AtomicInteger providerCalls = new AtomicInteger();

    @BeforeEach
    void isolateFromOtherReviewWork() {
        jdbc.sql("""
                UPDATE causal_model_review_work SET status = 'COMPLETED', claimed_until = NULL,
                    completed_at = now(), updated_at = now()
                WHERE status IN ('PENDING', 'CLAIMED')
                """).update();
        // Redrives other tests left due would otherwise be picked up first by redriveTechnical.
        jdbc.sql("UPDATE causal_model_review_work SET next_redrive_at = NULL WHERE next_redrive_at IS NOT NULL")
                .update();
        now.set(Instant.now().truncatedTo(ChronoUnit.MICROS));
    }

    @Test
    void crashAfterDispatchNeverPaysForASecondCall() {
        var request = registered();
        var worker = worker(
                prompt -> {
                    throw new Crash();
                },
                reviews,
                publisher,
                request);

        assertThatThrownBy(worker::runOnce).isInstanceOf(Crash.class);
        afterLease();
        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);

        assertThat(providerCalls)
                .as("an in-flight call with unknown outcome is never redispatched")
                .hasValue(1);
        assertThat(reviewOutcomes(request)).containsExactly("TECHNICAL_BLOCKED");
        assertThat(publishedOutcomes(request)).containsExactly("TECHNICAL_BLOCKED");
        assertThat(workStatus(request)).isEqualTo("COMPLETED");
    }

    @Test
    void unknownOutcomeIsPaidForAgainOnlyAfterAnExplicitOperatorRedrive() {
        var request = registered();
        var attempts = new AtomicInteger();
        var worker = worker(
                prompt -> {
                    if (attempts.incrementAndGet() == 1) throw new Crash();
                    return ACCEPT;
                },
                reviews,
                publisher,
                request);
        assertThatThrownBy(worker::runOnce).isInstanceOf(Crash.class);
        afterLease();
        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(jdbc.sql("SELECT last_error_code FROM causal_model_review_work WHERE request_id = :id")
                        .param("id", request.requestId())
                        .query(String.class)
                        .single())
                .isEqualTo(ProcessModelReview.OUTCOME_UNKNOWN_CODE);

        assertThat(worker.redriveTechnical()).as("no automatic redrive").isFalse();
        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.IDLE);
        assertThat(providerCalls).hasValue(1);

        assertThat(worker.scheduleUnknownOutcomeRedrive(request.requestId(), 10))
                .isEqualTo(1);
        assertThat(worker.scheduleUnknownOutcomeRedrive(request.requestId(), 10))
                .as("already scheduled")
                .isZero();
        assertThat(worker.redriveTechnical()).isTrue();
        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);

        assertThat(providerCalls)
                .as("exactly one more paid call, under a new generation")
                .hasValue(2);
        assertThat(jdbc.sql("""
                SELECT string_agg(r.review_generation || ':' || w.status, ',' ORDER BY r.review_generation)
                FROM causal_model_review_requests r JOIN causal_model_review_work w ON w.request_id = r.request_id
                WHERE r.hypothesis_id = :id
                """)
                        .param("id", request.hypothesisId())
                        .query(String.class)
                        .single())
                .isEqualTo("1:REDRIVEN,2:COMPLETED");
        assertThat(jdbc.sql("""
                SELECT string_agg(status, ',' ORDER BY started_at) FROM causal_model_review_calls WHERE hypothesis_id = :id
                """)
                        .param("id", request.hypothesisId())
                        .query(String.class)
                        .single())
                .as("the in-flight call stays as audit; the new generation has its own fence")
                .isEqualTo("STARTED,COMPLETED");
        assertThat(reviewOutcomes(request)).containsExactlyInAnyOrder("TECHNICAL_BLOCKED", "LLM_ACCEPT");
        assertThat(publishedOutcomes(request)).containsExactlyInAnyOrder("TECHNICAL_BLOCKED", "LLM_ACCEPT");
    }

    @Test
    void crashAfterProviderResponseReusesTheStoredResponse() {
        var request = registered();
        var faulty = new FaultyReviews(reviews, Fault.BEFORE);
        var worker = worker(prompt -> ACCEPT, faulty, publisher, request);

        assertThatThrownBy(worker::runOnce).isInstanceOf(Crash.class);
        afterLease();
        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);

        assertThat(providerCalls).hasValue(1);
        assertDeliveredOnce(request, "LLM_ACCEPT");
    }

    @Test
    void crashAfterReviewIsRecordedCompletesFromTheReview() {
        var request = registered();
        var faulty = new FaultyReviews(reviews, Fault.AFTER);
        var worker = worker(prompt -> ACCEPT, faulty, publisher, request);

        assertThatThrownBy(worker::runOnce).isInstanceOf(Crash.class);
        afterLease();
        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);

        assertThat(providerCalls).hasValue(1);
        assertDeliveredOnce(request, "LLM_ACCEPT");
    }

    @Test
    void databaseFailureInTheCompletionTransactionNeverPublishesAConflictingVerdict() {
        var request = registered();
        var faulty = new FailingPublisher(publisher);
        var worker = worker(prompt -> ACCEPT, reviews, faulty, request);

        assertThatThrownBy(worker::runOnce).isInstanceOf(TransientDataAccessResourceException.class);
        assertThat(publishedOutcomes(request))
                .as("the failed transaction rolled back its outbox row")
                .isEmpty();
        afterLease();
        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);

        assertThat(providerCalls).hasValue(1);
        assertDeliveredOnce(request, "LLM_ACCEPT");
    }

    @Test
    void crashInsideTheCompletionTransactionLosesNoOutboxRow() {
        var request = registered();
        var faulty = new FailingPublisher(publisher) {
            @Override
            void fail() {
                throw new Crash();
            }
        };
        var worker = worker(prompt -> ACCEPT, reviews, faulty, request);

        assertThatThrownBy(worker::runOnce).isInstanceOf(Crash.class);
        afterLease();
        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);

        assertThat(providerCalls).hasValue(1);
        assertDeliveredOnce(request, "LLM_ACCEPT");
    }

    private void assertDeliveredOnce(ModelReviewRequest request, String outcome) {
        assertThat(reviewOutcomes(request)).containsExactly(outcome);
        assertThat(publishedOutcomes(request))
                .as("exactly one notification, carrying the persisted verdict")
                .containsExactly(outcome);
        assertThat(jdbc.sql("""
                SELECT o.aggregate_id FROM outbox_events o WHERE o.event_type = 'causal-model-review.completed'
                  AND o.partition_key = :id
                """)
                        .param("id", request.hypothesisId().toString())
                        .query(UUID.class)
                        .single())
                .isEqualTo(jdbc.sql("SELECT review_id FROM causal_model_reviews WHERE hypothesis_id = :id")
                        .param("id", request.hypothesisId())
                        .query(UUID.class)
                        .single());
        assertThat(jdbc.sql("SELECT attempt_count FROM causal_model_review_calls WHERE request_id = :id")
                        .param("id", request.requestId())
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        assertThat(workStatus(request)).isEqualTo("COMPLETED");
    }

    private ModelReviewRequest registered() {
        var request = new ModelReviewRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                UUID.randomUUID().toString().replace("-", "").repeat(2),
                CausalModelTier.TERRA,
                List.of("TEMPORAL_INDETERMINATE"),
                now.get());
        assertThat(requests.register(request, "{\"verdict\":\"DEFER\"}", false)).isTrue();
        return request;
    }

    private ProcessModelReview worker(
            Function<Prompt, String> provider,
            CausalModelReviewStore reviewStore,
            CausalModelReviewPublisher reviewPublisher,
            ModelReviewRequest request) {
        ChatModel chatModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                providerCalls.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage(provider.apply(prompt)))));
            }

            @Override
            public ChatOptions getOptions() {
                return ChatOptions.builder().build();
            }
        };
        var adjudicator = new LlmCausalModelAdjudicator(
                () -> chatModel,
                CausalModelReviewResources.load(),
                objectMapper,
                "terra-model",
                "sol-model",
                telemetry,
                0,
                0,
                0,
                0,
                calls,
                now::get);
        return new ProcessModelReview(
                work,
                reviewStore,
                reviewPublisher,
                requests,
                analysisId -> Optional.of(detail(request)),
                adjudicator,
                now::get,
                transactions,
                LEASE,
                Duration.ofSeconds(10),
                Duration.ofMinutes(1),
                3,
                telemetry);
    }

    private void afterLease() {
        now.set(now.get().plus(LEASE).plusSeconds(1));
    }

    private List<String> reviewOutcomes(ModelReviewRequest request) {
        return jdbc.sql("SELECT outcome FROM causal_model_reviews WHERE hypothesis_id = :id")
                .param("id", request.hypothesisId())
                .query(String.class)
                .list();
    }

    private List<String> publishedOutcomes(ModelReviewRequest request) {
        return jdbc.sql("""
                SELECT payload->>'outcome' FROM outbox_events
                WHERE event_type = 'causal-model-review.completed' AND partition_key = :id
                """)
                .param("id", request.hypothesisId().toString())
                .query(String.class)
                .list();
    }

    private String workStatus(ModelReviewRequest request) {
        return jdbc.sql("SELECT status FROM causal_model_review_work WHERE request_id = :id")
                .param("id", request.requestId())
                .query(String.class)
                .single();
    }

    /** Luna agreed on CONTRIBUTES_TO, so a Terra accept is final and is not routed to Sol. */
    private static CausalAnalysisDetail detail(ModelReviewRequest request) {
        var at = Instant.parse("2026-11-06T00:00:00Z");
        var evidence = new CausalAnalysisDetail.CatalogEvidence(
                request.sourceEventId(),
                "evidence",
                UUID.randomUUID(),
                UUID.randomUUID(),
                "source",
                "provenance",
                1,
                false,
                at,
                "statement");
        return new CausalAnalysisDetail(
                2,
                request.analysisId(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                request.hypothesisId(),
                "CAUSAL",
                request.candidateId(),
                1,
                "b".repeat(64),
                UUID.randomUUID(),
                1,
                request.sourceEventId(),
                request.targetEventId(),
                null,
                null,
                "causal-analysis-v2",
                "c".repeat(64),
                request.inputFingerprint(),
                "d".repeat(64),
                new CausalAnalysisDetail.Temporal(
                        "BEFORE", "COMPATIBLE", 1L, List.of("SOURCE_BEFORE_TARGET"), "temporal-v1"),
                "CONTRIBUTES_TO",
                "SUPPORTED",
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                null,
                List.of(evidence),
                "PASS",
                null,
                null,
                at,
                UUID.randomUUID(),
                UUID.randomUUID(),
                List.of());
    }

    /** Simulated process death: not a RuntimeException, so no application handler can intercept it. */
    private static final class Crash extends Error {
        Crash() {
            super("simulated worker crash", null, false, false);
        }
    }

    private enum Fault {
        BEFORE,
        AFTER
    }

    /** Crashes once around the append-only review insert. */
    private static final class FaultyReviews implements CausalModelReviewStore {
        private final CausalModelReviewStore delegate;
        private final Fault fault;
        private boolean fired;

        FaultyReviews(CausalModelReviewStore delegate, Fault fault) {
            this.delegate = delegate;
            this.fault = fault;
        }

        @Override
        public Optional<CausalModelReview> find(
                UUID hypothesisId, String inputFingerprint, CausalModelTier tier, String promptVersion) {
            return delegate.find(hypothesisId, inputFingerprint, tier, promptVersion);
        }

        @Override
        public CausalModelReview recordOrLoad(CausalModelReview review, String reviewKey) {
            if (!fired && fault == Fault.BEFORE) {
                fired = true;
                throw new Crash();
            }
            var persisted = delegate.recordOrLoad(review, reviewKey);
            if (!fired && fault == Fault.AFTER) {
                fired = true;
                throw new Crash();
            }
            return persisted;
        }
    }

    /** Writes the outbox row, then fails once inside the completion transaction so it rolls back. */
    private static class FailingPublisher implements CausalModelReviewPublisher {
        private final CausalModelReviewPublisher delegate;
        private boolean fired;

        FailingPublisher(CausalModelReviewPublisher delegate) {
            this.delegate = delegate;
        }

        void fail() {
            throw new TransientDataAccessResourceException("simulated outbox commit failure");
        }

        @Override
        public void completed(UUID id, ModelReviewRequest request, CausalModelReview review) {
            delegate.completed(id, request, review);
            if (!fired) {
                fired = true;
                fail();
            }
        }

        @Override
        public void pendingSol(UUID id, ModelReviewRequest request, CausalModelReview review) {
            delegate.pendingSol(id, request, review);
            if (!fired) {
                fired = true;
                fail();
            }
        }
    }
}
