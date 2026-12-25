package dev.vlfors.chainnews.events.knowledgehypotheses;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Versioned notification used to dirty only discovery material that depends on this subject. */
public record KnowledgeHypothesisChanged(
        UUID messageId,
        UUID hypothesisId,
        long hypothesisVersion,
        KnowledgeHypothesis.SubjectKind subjectKind,
        UUID subjectId,
        KnowledgeHypothesis.RelationType relationType,
        KnowledgeHypothesis.Status status,
        String materialFingerprint,
        UUID correlationId,
        UUID causationId,
        Instant occurredAt,
        int schemaVersion) {
    public static final String EVENT_TYPE = "knowledge-hypothesis.changed";
    public static final String TOPIC = "knowledge-hypothesis.changed.v1";

    public KnowledgeHypothesisChanged {
        Objects.requireNonNull(messageId);
        Objects.requireNonNull(hypothesisId);
        Objects.requireNonNull(subjectKind);
        Objects.requireNonNull(subjectId);
        Objects.requireNonNull(relationType);
        Objects.requireNonNull(status);
        Objects.requireNonNull(materialFingerprint);
        Objects.requireNonNull(correlationId);
        Objects.requireNonNull(occurredAt);
        if (hypothesisVersion <= 0 || schemaVersion != 1) throw new IllegalArgumentException("invalid version");
    }
}
