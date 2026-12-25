package dev.vlfors.chainnews;

import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;
import dev.vlfors.chainnews.llmbudget.admission.PaidRunControl;
import dev.vlfors.chainnews.llmbudget.admission.PaidRunSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        properties = {
            "chainnews.paid-budget.enabled=true",
            "chainnews.paid-budget.auto-start-daily=false",
            "chainnews.paid-budget.global-daily-enabled=false",
            "chainnews.paid-budget.token-reservations-enabled=false",
            "chainnews.paid-budget.max-calls=10",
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
class PaidBudgetNoTokenReservationPersistenceIT {
    @Autowired
    PaidCallGate gate;

    @Autowired
    PaidRunControl runs;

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
        runs.start("alpha-no-token-reservation", "test");
    }

    @Test
    void dispatchKeepsTokenReservationsAtZeroButRetainsTheUsdFenceAndSettledLimits() {
        var duringDispatch = new AtomicReference<PaidRunSnapshot>();

        gate.call(
                new PaidCallRequest(PaidCallStage.EXTRACTION, "alpha", 1, 1, "PRIMARY", "openrouter", "test-model", 10),
                () -> {
                    duringDispatch.set(runs.current().orElseThrow());
                    return "ok";
                },
                ignored -> new PaidCallUsage(8L, 2L, 0L));

        assertThat(duringDispatch.get()).satisfies(snapshot -> {
            assertThat(snapshot.reservedInputTokens()).isZero();
            assertThat(snapshot.reservedOutputTokens()).isZero();
            assertThat(snapshot.reservedUsd()).isEqualByComparingTo(new BigDecimal("0.00002000"));
        });
        assertThat(runs.current().orElseThrow()).satisfies(snapshot -> {
            assertThat(snapshot.status()).isEqualTo("ACTIVE");
            assertThat(snapshot.settledInputTokens()).isEqualTo(8);
            assertThat(snapshot.settledOutputTokens()).isEqualTo(2);
            assertThat(snapshot.reservedInputTokens()).isZero();
            assertThat(snapshot.reservedOutputTokens()).isZero();
        });
    }
}
