package dev.vlfors.chainnews;

import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;
import dev.vlfors.chainnews.llmbudget.admission.PaidRunControl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        properties = {
            "chainnews.paid-budget.enabled=true",
            "chainnews.paid-budget.auto-start-daily=false",
            "chainnews.paid-budget.global-daily-enabled=true",
            "chainnews.paid-budget.token-reservations-enabled=true",
            "chainnews.paid-budget.max-calls=10",
            "chainnews.paid-budget.max-input-tokens=10000",
            "chainnews.paid-budget.max-output-tokens=1000",
            "chainnews.paid-budget.stage-max-output-tokens.extraction=1000",
            "chainnews.paid-budget.stage-max-output-tokens-per-call.extraction=5",
            "chainnews.paid-budget.global-daily-max-calls=1",
            "chainnews.paid-budget.global-daily-max-input-tokens=10000",
            "chainnews.paid-budget.global-daily-max-output-tokens=1000",
            "chainnews.paid-budget.frozen-prices=openrouter|test-model|1|2|0.5",
            "chainnews.causality.enabled=false",
            "chainnews.events.extraction.enabled=false",
            "chainnews.events.embedding.enabled=false"
        })
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class PaidBudgetGlobalDailyPersistenceIT {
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
    }

    @Test
    void enabledDailyCapIsSharedAcrossOtherwiseIndependentRuns() {
        var providerCalls = new AtomicInteger();
        var first = runs.start("first", "test");
        gate.call(
                request("first"),
                () -> {
                    providerCalls.incrementAndGet();
                    return "ok";
                },
                ignored -> new PaidCallUsage(8L, 2L, 0L));
        runs.close(first.runId(), "test");
        runs.start("second", "test");

        assertThatThrownBy(() -> gate.call(
                        request("second"),
                        () -> {
                            providerCalls.incrementAndGet();
                            return "forbidden";
                        },
                        ignored -> new PaidCallUsage(8L, 2L, 0L)))
                .isInstanceOf(PaidBudgetBlockedException.class)
                .hasMessageContaining("GLOBAL_DAILY_CALL_LIMIT");

        assertThat(providerCalls).hasValue(1);
        assertThat(runs.current().orElseThrow().stopReason()).isEqualTo("GLOBAL_DAILY_CALL_LIMIT");
    }

    private static PaidCallRequest request(String workId) {
        return new PaidCallRequest(PaidCallStage.EXTRACTION, workId, 1, 1, "PRIMARY", "openrouter", "test-model", 10);
    }
}
