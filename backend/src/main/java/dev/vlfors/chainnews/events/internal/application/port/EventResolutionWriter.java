package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.resolution.write.EventResolutionWriteCommand;
import dev.vlfors.chainnews.events.internal.application.resolution.write.EventResolutionWriteResult;
import dev.vlfors.chainnews.events.internal.application.reconciliation.EventMembershipReassignmentPage;

import java.util.UUID;

/**
 * Atomic persistence boundary for attach, create, and defer decisions, and for detaching the
 * mentions of extraction runs replaced by a re-extraction. Only the latest run of an article
 * belongs to canonical Events: a superseded mention is never assigned.
 */
public interface EventResolutionWriter {

    EventResolutionWriteResult write(EventResolutionWriteCommand command);

    /** Detaches every mention of {@code supersededRunId}; returns the number of detached assignments. */
    int detachRun(UUID supersededRunId, UUID correlationId);

    /** Detaches up to {@code limit} mentions of superseded runs that still have an assignment. */
    int detachSupersededMentions(int limit, UUID correlationId);

    /** Applies one idempotent bounded page of a canonical Event merge/split operation. */
    int reassign(EventMembershipReassignmentPage page);
}
