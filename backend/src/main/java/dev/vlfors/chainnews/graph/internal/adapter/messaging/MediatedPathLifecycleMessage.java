package dev.vlfors.chainnews.graph.internal.adapter.messaging;

import java.util.UUID;

/** Safe notification header; graph reads the immutable path detail from PostgreSQL. */
record MediatedPathLifecycleMessage(
        UUID messageId,
        Integer schemaVersion,
        UUID pathId,
        Long pathVersion,
        UUID sourceEventId,
        UUID targetEventId,
        String mediation,
        String status,
        String materialFingerprint) {}
