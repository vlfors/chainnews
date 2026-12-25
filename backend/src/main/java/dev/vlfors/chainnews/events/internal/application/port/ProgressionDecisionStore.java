package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.extraction.ProgressionDecision;

import java.util.UUID;

/** Idempotent audit of the progression policy applied to a mention. */
public interface ProgressionDecisionStore {

    void record(UUID mentionId, ProgressionDecision decision);
}
