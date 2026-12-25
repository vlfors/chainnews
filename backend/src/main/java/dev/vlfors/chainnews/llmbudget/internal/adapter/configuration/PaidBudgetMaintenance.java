package dev.vlfors.chainnews.llmbudget.internal.adapter.configuration;

import dev.vlfors.chainnews.llmbudget.admission.PaidRunControl;
import dev.vlfors.chainnews.llmbudget.internal.application.BudgetRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Objects;

final class PaidBudgetMaintenance implements ApplicationRunner {
    private static final Logger LOG = LoggerFactory.getLogger(PaidBudgetMaintenance.class);
    private final BudgetRepository repository;
    private final PaidRunControl runs;
    private final PaidBudgetProperties properties;
    private final Clock clock;

    PaidBudgetMaintenance(
            BudgetRepository repository, PaidRunControl runs, PaidBudgetProperties properties, Clock clock) {
        this.repository = Objects.requireNonNull(repository);
        this.runs = Objects.requireNonNull(runs);
        this.properties = Objects.requireNonNull(properties);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public void run(ApplicationArguments args) {
        if (properties.autoStartDaily()) ensureDailyRun();
    }

    @Scheduled(fixedDelayString = "${chainnews.paid-budget.recovery-delay:PT1M}")
    void recoverExpired() {
        var recovered = repository.recoverExpired(clock.instant(), 100);
        if (recovered > 0) LOG.warn("paid budget recovered expired attempts count={}", recovered);
    }

    @Scheduled(cron = "${chainnews.paid-budget.daily-cron:0 0 0 * * *}", zone = "${chainnews.paid-budget.zone-id:UTC}")
    void rotateDaily() {
        if (properties.autoStartDaily()) ensureDailyRun();
    }

    private void ensureDailyRun() {
        var label = "daily:" + LocalDate.now(clock.withZone(properties.periodZone()));
        if (repository.findByLabel(label).isPresent()) return;
        var current = runs.current();
        if (current.isPresent() && "ACTIVE".equals(current.orElseThrow().status())) {
            if (clock.instant().isBefore(current.orElseThrow().deadlineAt())) {
                LOG.info(
                        "daily paid run not started because another run is active runId={}",
                        current.orElseThrow().runId());
                return;
            }
            runs.stop(current.orElseThrow().runId(), "DEADLINE", "daily-scheduler");
        }
        runs.current().ifPresent(snapshot -> runs.close(snapshot.runId(), "daily-scheduler"));
        runs.start(label, "daily-scheduler");
    }
}
