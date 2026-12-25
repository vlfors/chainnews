package dev.vlfors.chainnews.events.internal.application.reconciliation;

import dev.vlfors.chainnews.events.reconciliation.EventReconciliationCommand;

import java.util.List;
import java.util.UUID;

public record EventMembershipReassignmentPage(
        UUID operationId,
        long operationVersion,
        UUID leaseToken,
        String reasonCode,
        String policyVersion,
        List<EventReconciliationCommand.Move> moves,
        UUID correlationId,
        UUID causationId) {
    public EventMembershipReassignmentPage {
        moves = List.copyOf(moves);
        if (moves.isEmpty()) throw new IllegalArgumentException("page must not be empty");
    }
}
