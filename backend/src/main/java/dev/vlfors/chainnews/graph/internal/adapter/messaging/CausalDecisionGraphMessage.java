package dev.vlfors.chainnews.graph.internal.adapter.messaging;

import java.util.UUID;

/** Wake-up for one hypothesis after a decision. Field values come from the PostgreSQL snapshot. */
record CausalDecisionGraphMessage(
        UUID messageId, Integer schemaVersion, UUID decisionId, Long decisionVersion, UUID hypothesisId) {}
