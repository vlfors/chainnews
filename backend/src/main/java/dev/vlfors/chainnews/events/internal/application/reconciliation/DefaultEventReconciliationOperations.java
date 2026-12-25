package dev.vlfors.chainnews.events.internal.application.reconciliation;

import dev.vlfors.chainnews.events.internal.application.port.EventReconciliationStore;
import dev.vlfors.chainnews.events.internal.application.port.EventResolutionWriter;
import dev.vlfors.chainnews.events.reconciliation.EventReconciliationCommand;
import dev.vlfors.chainnews.events.reconciliation.EventReconciliationOperations;
import dev.vlfors.chainnews.events.reconciliation.EventReconciliationProgress;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

@Service
class DefaultEventReconciliationOperations implements EventReconciliationOperations {
    private final EventReconciliationStore store;
    private final EventResolutionWriter writer;
    private final Clock clock;

    DefaultEventReconciliationOperations(EventReconciliationStore store, EventResolutionWriter writer, Clock clock) {
        this.store = store;
        this.writer = writer;
        this.clock = clock;
    }

    @Override
    public SubmitOutcome submit(EventReconciliationCommand command) {
        return store.submit(command);
    }

    @Override
    public PageOutcome processNextPage(UUID operationId, int pageSize) {
        var before = store.progress(operationId);
        if (before.isEmpty()) return PageOutcome.NOT_FOUND;
        if (before.orElseThrow().status() == EventReconciliationProgress.Status.COMPLETED) return PageOutcome.COMPLETED;
        var page = store.claim(operationId, pageSize, clock.instant(), Duration.ofMinutes(2));
        if (page.isEmpty()) return PageOutcome.BUSY;
        var claimed = page.orElseThrow();
        try {
            writer.reassign(claimed);
            var progress = store.complete(claimed, clock.instant());
            return progress.status() == EventReconciliationProgress.Status.COMPLETED
                    ? PageOutcome.COMPLETED
                    : PageOutcome.APPLIED;
        } catch (RuntimeException failure) {
            store.failed(claimed, failure.getClass().getSimpleName(), clock.instant());
            throw failure;
        }
    }

    @Override
    public Optional<EventReconciliationProgress> progress(UUID operationId) {
        return store.progress(operationId);
    }
}
