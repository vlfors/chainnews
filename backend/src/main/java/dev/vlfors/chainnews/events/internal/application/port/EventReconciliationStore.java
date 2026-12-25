package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.reconciliation.EventMembershipReassignmentPage;
import dev.vlfors.chainnews.events.reconciliation.EventReconciliationCommand;
import dev.vlfors.chainnews.events.reconciliation.EventReconciliationOperations;
import dev.vlfors.chainnews.events.reconciliation.EventReconciliationProgress;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface EventReconciliationStore {
    EventReconciliationOperations.SubmitOutcome submit(EventReconciliationCommand command);

    Optional<EventMembershipReassignmentPage> claim(UUID operationId, int pageSize, Instant now, Duration lease);

    EventReconciliationProgress complete(EventMembershipReassignmentPage page, Instant at);

    void failed(EventMembershipReassignmentPage page, String errorCode, Instant at);

    Optional<EventReconciliationProgress> progress(UUID operationId);
}
