package dev.vlfors.chainnews.events.internal.application.port;

import java.util.UUID;

/** Recomputes only proposition bindings that depend on one changed mention. */
public interface PropositionBindingLedger {
    int refreshForMention(UUID mentionId, UUID correlationId, UUID causationId);
}
