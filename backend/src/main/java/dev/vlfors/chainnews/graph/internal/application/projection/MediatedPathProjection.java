package dev.vlfors.chainnews.graph.internal.application.projection;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Queryable mechanism path projection. It is deliberately not a causal relation projection. */
public record MediatedPathProjection(
        UUID pathId,
        long pathVersion,
        UUID sourceEventId,
        UUID targetEventId,
        String mediation,
        String status,
        UUID endToEndRelationId,
        Long endToEndRelationVersion,
        String fingerprint,
        List<Step> steps,
        Instant recordedAt) {
    public MediatedPathProjection {
        steps = List.copyOf(steps);
    }

    public boolean active() {
        return "ACTIVE".equals(status);
    }

    public record Step(
            int position,
            String causeRef,
            String effectRef,
            String operator,
            String polarity,
            String modality,
            String content,
            String propositionFingerprint,
            List<String> evidenceIds,
            String basis) {
        public Step {
            evidenceIds = List.copyOf(evidenceIds);
        }
    }
}
