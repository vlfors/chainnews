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

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        properties = {
            "chainnews.paid-budget.enabled=true",
            "chainnews.paid-budget.auto-start-daily=false",
            "chainnews.paid-budget.global-daily-enabled=false",
            "chainnews.paid-budget.token-reservations-enabled=false",
            "chainnews.paid-budget.usd-only-mode=true",
            "chainnews.paid-budget.max-articles=1",
            "chainnews.paid-budget.max-calls=1",
            "chainnews.paid-budget.max-input-tokens=5",
            "chainnews.paid-budget.max-output-tokens=5",
            "chainnews.paid-budget.max-concurrency=1",
            "chainnews.paid-budget.max-usd=0.00005",
            "chainnews.paid-budget.usd-safety-reserve=0",
            "chainnews.paid-budget.stage-max-output-tokens.extraction=5",
            "chainnews.paid-budget.stage-max-output-tokens-per-call.extraction=5",
            "chainnews.paid-budget.frozen-prices=openrouter|test-model|1|2|0",
            "chainnews.causality.enabled=false",
            "chainnews.events.extraction.enabled=false",
            "chainnews.events.embedding.enabled=false"
        })
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class PaidBudgetUsdOnlyPersistenceIT {
    @Autowired
    PaidCallGate gate;

    @Autowired
    PaidRunControl runs;

    @Autowired
    BudgetRepository repository;

    @Autowired
    JdbcClient jdbc;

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
        runs.start("usd-only", "test");
    }

    @Test
    void bypassesNonMonetaryCapsButStillStopsAtTheRunUsdFence() {
        for (var index = 1; index <= 3; index++) {
            assertThat(gate.call(request("call-" + index), () -> "ok", ignored -> usage()))
                    .isEqualTo("ok");
        }

        assertThatThrownBy(() -> gate.call(request("usd-stop"), () -> "forbidden", ignored -> usage()))
                .isInstanceOf(PaidBudgetBlockedException.class)
                .hasMessageContaining("USD_LIMIT");
        assertThat(runs.current().orElseThrow()).satisfies(run -> {
            assertThat(run.settledCalls()).isEqualTo(3);
            assertThat(run.settledInputTokens()).isEqualTo(24);
            assertThat(run.status()).isEqualTo("STOPPED");
            assertThat(run.stopReason()).isEqualTo("USD_LIMIT");
        });
    }

    @Test
    void resumesAfterTheInformationalDeadline() {
        var run = runs.current().orElseThrow();
        jdbc.sql("UPDATE paid_budget_runs SET deadline_at=now() - interval '1 minute' WHERE run_id=:run")
                .param("run", run.runId())
                .update();
        runs.stop(run.runId(), "TECHNICAL_PAUSE", "test");

        assertThat(runs.resume(run.runId(), "test").status()).isEqualTo("ACTIVE");
        assertThat(gate.call(request("after-deadline"), () -> "ok", ignored -> usage()))
                .isEqualTo("ok");
    }

    @Test
    void usesTheStoredOutputLimitForTheUsdReserveAndResumedDispatch() {
        var runId = runs.current().orElseThrow().runId();
        jdbc.sql("""
                UPDATE paid_budget_stage_usage SET max_output_tokens_per_call=2
                WHERE run_id=:run AND stage='EXTRACTION'
                """).param("run", runId).update();
        runs.stop(runId, "TECHNICAL_PAUSE", "test");
        assertThat(runs.resume(runId, "test").status()).isEqualTo("ACTIVE");
        var request = request("stored-output-limit");

        var reservation = repository.reserve(request, Instant.now(), LocalDate.now());

        assertThat(reservation.decision().allowed()).isTrue();
        assertThat(reservation.maximumOutputTokens()).isEqualTo(2);
        var requestedLimit = gate.callWithOutputLimit(request, maximum -> maximum, ignored -> usage());
        assertThat(requestedLimit).isEqualTo(2);
        assertThat(jdbc.sql("SELECT reserved_usd FROM paid_budget_attempts WHERE attempt_id=:id")
                        .param("id", reservation.attemptId())
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("0.00001400");
        assertThat(runs.current().orElseThrow().settledCalls()).isEqualTo(1);
    }

    private static PaidCallRequest request(String workId) {
        return new PaidCallRequest(PaidCallStage.EXTRACTION, workId, 1, 1, "PRIMARY", "openrouter", "test-model", 10);
    }

    private static PaidCallUsage usage() {
        return new PaidCallUsage(8L, 2L, 0L, "provider-request");
    }
}
