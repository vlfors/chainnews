package dev.vlfors.chainnews.graph.internal.adapter.messaging;

import java.util.UUID;

record RelationLifecycleMessage(
        UUID messageId,
        Integer schemaVersion,
        UUID relationId,
        Long relationVersion,
        String status,
        UUID sourceEventId,
        UUID targetEventId,
        String relationType) {}
