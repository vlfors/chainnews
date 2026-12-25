package dev.vlfors.chainnews;

import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;
import dev.vlfors.chainnews.llmbudget.admission.PaidRunControl;
import dev.vlfors.chainnews.llmbudget.internal.application.BudgetRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        properties = {
            "chainnews.paid-budget.enabled=true",
            "chainnews.paid-budget.auto-start-daily=false",
            "chainnews.paid-budget.global-daily-enabled=false",
            "chainnews.paid-budget.token-reservations-enabled=true",
            "chainnews.paid-budget.max-calls=1",
            "chainnews.paid-budget.max-input-tokens=1000",
            "chainnews.paid-budget.max-output-tokens=100",
            "chainnews.paid-budget.max-concurrency=1",
            "chainnews.paid-budget.max-usd=10",
            "chainnews.paid-budget.stage-max-output-tokens.extraction=100",
            "chainnews.paid-budget.stage-max-output-tokens-per-call.extraction=5",
            "chainnews.paid-budget.frozen-prices=openrouter|test-model|1|2|0.5",
            "chainnews.causality.enabled=false",
            "chainnews.events.extraction.enabled=false",
            "chainnews.events.embedding.enabled=false"
        })
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class PaidBudgetPersistenceIT {
    @Autowired
    PaidCallGate gate;

    @Autowired
    PaidRunControl runs;

    @Autowired
    BudgetRepository repository;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @BeforeEach
    void clean() {
        jdbc.sql("DELETE FROM paid_budget_actions").update();
        jdbc.sql("DELETE FROM paid_budget_attempts").update();
        jdbc.sql("DELETE FROM paid_budget_articles").update();
        jdbc.sql("DELETE FROM paid_budget_daily_usage").update();
        jdbc.sql("UPDATE paid_budget_control SET current_run_id=NULL WHERE singleton")
                .update();
        jdbc.sql("DELETE FROM paid_budget_prices").update();
        jdbc.sql("DELETE FROM paid_budget_stage_usage").update();
        jdbc.sql("DELETE FROM paid_budget_runs").update();
        runs.start("test-run", "test");
    }

    @Test
    void concurrentWorkersCannotExceedTheLastCallSlot() throws Exception {
        var enteredProvider = new CountDownLatch(1);
        var releaseProvider = new CountDownLatch(1);
        var providerCalls = new AtomicInteger();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> gate.call(
                    request("first"),
                    () -> {
                        providerCalls.incrementAndGet();
                        enteredProvider.countDown();
                        try {
                            assertThat(releaseProvider.await(5, TimeUnit.SECONDS))
                                    .isTrue();
                        } catch (InterruptedException failure) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(failure);
                        }
                        return "ok";
                    },
                    ignored -> usage()));
            assertThat(enteredProvider.await(5, TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> gate.call(
                            request("second"),
                            () -> {
                                providerCalls.incrementAndGet();
                                return "forbidden";
                            },
                            ignored -> usage()))
                    .isInstanceOf(PaidBudgetBlockedException.class)
                    .hasMessageContaining("RUN_CALL_LIMIT");

            releaseProvider.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("ok");
        }
        assertThat(providerCalls).hasValue(1);
        assertThat(runs.current().orElseThrow()).satisfies(snapshot -> {
            assertThat(snapshot.admittedCalls()).isEqualTo(1);
            assertThat(snapshot.settledCalls()).isEqualTo(1);
            assertThat(snapshot.status()).isEqualTo("STOPPED");
            assertThat(snapshot.stopReason()).isEqualTo("RUN_CALL_LIMIT");
        });
    }

    @Test
    void settledAttemptCannotPayTwiceOnReplay() {
        var calls = new AtomicInteger();
        assertThat(gate.call(
                        request("same"),
                        () -> {
                            calls.incrementAndGet();
                            return "first";
                        },
                        ignored -> usage()))
                .isEqualTo("first");

        assertThatThrownBy(() -> gate.call(
                        request("same"),
                        () -> {
                            calls.incrementAndGet();
                            return "second";
                        },
                        ignored -> usage()))
                .isInstanceOf(PaidBudgetBlockedException.class)
                .hasMessageContaining("ATTEMPT_SETTLED");
        assertThat(calls).hasValue(1);
        assertThat(jdbc.sql("SELECT provider_request_id FROM paid_budget_attempts WHERE work_id='same'")
                        .query(String.class)
                        .single())
                .isEqualTo("provider-request-test");
        assertThat(jdbc.sql("SELECT count(*) FROM paid_budget_daily_usage")
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(runs.find(runs.current().orElseThrow().runId()).orElseThrow())
                .satisfies(snapshot -> {
                    assertThat(snapshot.maxCalls()).isEqualTo(1);
                    assertThat(snapshot.globalDailyEnabled()).isFalse();
                    assertThat(snapshot.prices()).containsKey("openrouter/test-model");
                    assertThat(snapshot.stages().get("EXTRACTION").reservedUsd())
                            .isZero();
                    assertThat(snapshot.stages().get("EXTRACTION").settledUsd()).isPositive();
                });
    }

    @Test
    void settledAttemptSurvivesDownstreamTransactionRollback() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertThat(gate.call(request("downstream-rollback"), () -> "paid-response", ignored -> usage()))
                    .isEqualTo("paid-response");
            status.setRollbackOnly();
        });

        assertThat(jdbc.sql("SELECT state FROM paid_budget_attempts WHERE work_id='downstream-rollback'")
                        .query(String.class)
                        .single())
                .isEqualTo("SETTLED");
        assertThat(runs.current().orElseThrow()).satisfies(snapshot -> {
            assertThat(snapshot.admittedCalls()).isEqualTo(1);
            assertThat(snapshot.settledCalls()).isEqualTo(1);
            assertThat(snapshot.inflightCalls()).isZero();
        });
    }

    @Test
    void emergencyStopDoesNotWaitForProviderOrOuterTransaction() throws Exception {
        var enteredProvider = new CountDownLatch(1);
        var releaseProvider = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var paidWork =
                    executor.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                        gate.call(
                                request("slow-provider"),
                                () -> {
                                    enteredProvider.countDown();
                                    try {
                                        assertThat(releaseProvider.await(5, TimeUnit.SECONDS))
                                                .isTrue();
                                    } catch (InterruptedException failure) {
                                        Thread.currentThread().interrupt();
                                        throw new RuntimeException(failure);
                                    }
                                    return "paid-response";
                                },
                                ignored -> usage());
                        status.setRollbackOnly();
                    }));
            assertThat(enteredProvider.await(5, TimeUnit.SECONDS)).isTrue();

            var run = runs.current().orElseThrow();
            var stopped = executor.submit(() -> runs.stop(run.runId(), "OPERATOR", "test"));
            assertThat(stopped.get(2, TimeUnit.SECONDS).status()).isEqualTo("STOPPED");

            releaseProvider.countDown();
            paidWork.get(5, TimeUnit.SECONDS);
        }
        assertThat(jdbc.sql("SELECT state FROM paid_budget_attempts WHERE work_id='slow-provider'")
                        .query(String.class)
                        .single())
                .isEqualTo("SETTLED");
    }

    @Test
    void reservationUsesTheMoreExpensiveInputRateUntilCachedUsageIsKnown() {
        var reservation = repository.reserve(request("conservative-price"), Instant.now(), LocalDate.now());

        assertThat(reservation.decision().allowed()).isTrue();
        assertThat(jdbc.sql("SELECT reserved_usd FROM paid_budget_attempts WHERE attempt_id=:id")
                        .param("id", reservation.attemptId())
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("0.00002000");
    }

    @Test
    void providerUsageAbovePerCallReservationStopsTheRun() {
        gate.call(request("provider-overrun"), () -> "ok", ignored -> new PaidCallUsage(8L, 6L, 0L));

        assertThat(runs.current().orElseThrow()).satisfies(snapshot -> {
            assertThat(snapshot.status()).isEqualTo("STOPPED");
            assertThat(snapshot.stopReason()).isEqualTo("PROVIDER_USAGE_RESERVATION_OVERRUN");
        });
    }

    @Test
    void reconciliationStoresProviderDifferenceAndVerifiesMatchingCost() {
        gate.call(request("reconciled"), () -> "ok", ignored -> usage());
        var runId = runs.current().orElseThrow().runId();

        var reconciled = runs.reconcile(runId, new BigDecimal("0.00001200"), "test");

        assertThat(reconciled.costStatus()).isEqualTo("VERIFIED");
        assertThat(reconciled.providerUsd()).isEqualByComparingTo("0.00001200");
        assertThat(reconciled.reconciliationDifferenceUsd()).isZero();
        assertThat(reconciled.reconciliationDifferencePercent()).isZero();
    }

    @Test
    void missingProviderUsageStopsWithUnverifiedCost() {
        gate.call(request("missing-usage"), () -> "ok", ignored -> new PaidCallUsage(null, null, null));

        assertThat(runs.current().orElseThrow()).satisfies(snapshot -> {
            assertThat(snapshot.status()).isEqualTo("STOPPED");
            assertThat(snapshot.stopReason()).isEqualTo("PROVIDER_TOKEN_USAGE_UNAVAILABLE");
            assertThat(snapshot.costStatus()).isEqualTo("COST_UNVERIFIED");
        });
    }

    @Test
    void explicitResumeAndNewSemanticAttemptPreserveTheOriginalAuditRow() {
        var run = runs.current().orElseThrow();
        runs.stop(run.runId(), "OPERATOR", "test");
        runs.resume(run.runId(), "test");

        gate.call(
                new PaidCallRequest(
                        PaidCallStage.EXTRACTION, "redrive", 2, 1, "PRIMARY", "openrouter", "test-model", 10),
                () -> "ok",
                ignored -> usage());

        assertThat(jdbc.sql("SELECT action FROM paid_budget_actions WHERE run_id=:run ORDER BY occurred_at")
                        .param("run", run.runId())
                        .query(String.class)
                        .list())
                .containsSubsequence("STOP", "RESUME");
        assertThat(jdbc.sql("SELECT semantic_attempt FROM paid_budget_attempts WHERE work_id='redrive'")
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void emergencyStopWinsBeforeReservedAttemptDispatch() {
        var reservation = repository.reserve(request("reserved"), Instant.now(), LocalDate.now());
        assertThat(reservation.decision().allowed()).isTrue();
        var run = runs.current().orElseThrow();

        runs.stop(run.runId(), "OPERATOR", "test");

        assertThat(repository.dispatch(reservation.attemptId(), Instant.now()))
                .extracting(BudgetRepository.Decision::allowed, BudgetRepository.Decision::reason)
                .containsExactly(false, "OPERATOR");
        assertThat(jdbc.sql("SELECT state FROM paid_budget_attempts WHERE attempt_id=:id")
                        .param("id", reservation.attemptId())
                        .query(String.class)
                        .single())
                .isEqualTo("RESERVED");
    }

    @Test
    void crashAfterDispatchIsOutcomeUnknownAndRemainsCharged() {
        assertThatThrownBy(() -> gate.call(
                        request("unknown"),
                        () -> {
                            throw new IllegalStateException("transport lost after send");
                        },
                        ignored -> usage()))
                .isInstanceOf(IllegalStateException.class);

        assertThat(jdbc.sql("SELECT state FROM paid_budget_attempts WHERE work_id='unknown'")
                        .query(String.class)
                        .single())
                .isEqualTo("OUTCOME_UNKNOWN");
        assertThat(runs.current().orElseThrow()).satisfies(snapshot -> {
            assertThat(snapshot.admittedCalls()).isEqualTo(1);
            assertThat(snapshot.reservedInputTokens()).isEqualTo(10);
            assertThat(snapshot.inflightCalls()).isZero();
            assertThat(snapshot.costStatus()).isEqualTo("COST_UNVERIFIED");
        });
    }

    @Test
    void crashBeforeDispatchReservationExpiresAndReleasesCapacity() {
        var past = Instant.now().minusSeconds(600);
        var reservation = repository.reserve(request("expired"), past, LocalDate.now());
        assertThat(reservation.decision().allowed()).isTrue();

        assertThat(repository.recoverExpired(Instant.now(), 10)).isEqualTo(1);

        assertThat(runs.current().orElseThrow()).satisfies(snapshot -> {
            assertThat(snapshot.admittedCalls()).isZero();
            assertThat(snapshot.reservedInputTokens()).isZero();
        });
        assertThat(jdbc.sql("SELECT state FROM paid_budget_attempts WHERE attempt_id=:id")
                        .param("id", reservation.attemptId())
                        .query(String.class)
                        .single())
                .isEqualTo("CANCELLED_BEFORE_DISPATCH");
    }

    private static PaidCallRequest request(String workId) {
        return new PaidCallRequest(PaidCallStage.EXTRACTION, workId, 1, 1, "PRIMARY", "openrouter", "test-model", 10);
    }

    private static PaidCallUsage usage() {
        return new PaidCallUsage(8L, 2L, 0L, "provider-request-test");
    }
}
