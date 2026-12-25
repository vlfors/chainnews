package dev.vlfors.chainnews.llmbudget.internal.application;

import dev.vlfors.chainnews.llmbudget.admission.PaidRunControl;
import dev.vlfors.chainnews.llmbudget.admission.PaidRunSnapshot;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class DefaultPaidRunControl implements PaidRunControl {
    private final BudgetRepository repository;
    private final BudgetManifest manifest;
    private final Clock clock;

    public DefaultPaidRunControl(BudgetRepository repository, BudgetManifest manifest, Clock clock) {
        this.repository = Objects.requireNonNull(repository);
        this.manifest = Objects.requireNonNull(manifest);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public PaidRunSnapshot start(String label, String actor) {
        return repository.start(
                UUID.randomUUID(), text(label, "label"), text(actor, "actor"), clock.instant(), manifest);
    }

    @Override
    public Optional<PaidRunSnapshot> current() {
        return repository.current();
    }

    @Override
    public Optional<PaidRunSnapshot> find(UUID runId) {
        return repository.find(Objects.requireNonNull(runId));
    }

    @Override
    public PaidRunSnapshot stop(UUID runId, String reason, String actor) {
        return repository.stop(runId, text(reason, "reason"), text(actor, "actor"), clock.instant());
    }

    @Override
    public PaidRunSnapshot resume(UUID runId, String actor) {
        return repository.resume(runId, text(actor, "actor"), clock.instant());
    }

    @Override
    public PaidRunSnapshot close(UUID runId, String actor) {
        return repository.close(runId, text(actor, "actor"), clock.instant());
    }

    @Override
    public PaidRunSnapshot reconcile(UUID runId, BigDecimal providerUsd, String actor) {
        Objects.requireNonNull(providerUsd);
        if (providerUsd.signum() < 0) throw new IllegalArgumentException("providerUsd must not be negative");
        return repository.reconcile(
                runId,
                providerUsd,
                text(actor, "actor"),
                clock.instant(),
                manifest.reconciliationAbsoluteTolerance(),
                manifest.reconciliationRelativeTolerance());
    }

    private static String text(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.strip();
    }
}
