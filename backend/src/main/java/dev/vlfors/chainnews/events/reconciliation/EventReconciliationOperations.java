package dev.vlfors.chainnews.events.reconciliation;

import java.util.Optional;
import java.util.UUID;

public interface EventReconciliationOperations {
    SubmitOutcome submit(EventReconciliationCommand command);

    PageOutcome processNextPage(UUID operationId, int pageSize);

    Optional<EventReconciliationProgress> progress(UUID operationId);

    enum SubmitOutcome {
        APPLIED,
        UNCHANGED,
        STALE
    }

    enum PageOutcome {
        APPLIED,
        COMPLETED,
        BUSY,
        NOT_FOUND
    }
}
