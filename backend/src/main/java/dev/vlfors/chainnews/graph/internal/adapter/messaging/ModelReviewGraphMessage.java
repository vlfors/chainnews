package dev.vlfors.chainnews.graph.internal.adapter.messaging;

import java.util.UUID;

/** Wake-up for one hypothesis. The projection is read from PostgreSQL, not from this payload. */
record ModelReviewGraphMessage(UUID messageId, Integer schemaVersion, UUID reviewId, UUID hypothesisId) {}
