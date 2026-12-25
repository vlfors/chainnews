package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.extraction.ExtractionResult;

import java.util.UUID;

/**
 * Stores one validated extraction result and all of its event mentions.
 */
public interface ExtractionResultStore {

    /**
     * Persists the result atomically and returns its durable run identifier.
     * If the same reproducible extraction key already exists, returns the
     * existing identifier without duplicating mentions.
     */
    UUID save(UUID requestedRunId, ExtractionResult result);

    /**
     * Links a re-extraction run to the immutable run it replaces. Repeating
     * the same link is a no-op.
     */
    void recordSupersession(UUID supersededRunId, UUID supersedingRunId, UUID requestEventId);
}
