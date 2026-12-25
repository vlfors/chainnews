package dev.vlfors.chainnews.events.internal.application.entity;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record MentionEntityResolution(
        int argumentIndex,
        EventArgumentRole role,
        String sourceName,
        String normalizedName,
        EntityResolutionStatus status,
        Optional<UUID> selectedEntityId,
        double confidence,
        List<EntityResolutionReason> reasonCodes,
        List<EntityResolutionCandidate> candidates,
        EvidenceReference evidence) {
    /** Resolution without a recorded evidence fragment (REL-35 fields optional). */
    public MentionEntityResolution(
            int argumentIndex,
            EventArgumentRole role,
            String sourceName,
            String normalizedName,
            EntityResolutionStatus status,
            Optional<UUID> selectedEntityId,
            double confidence,
            List<EntityResolutionReason> reasonCodes,
            List<EntityResolutionCandidate> candidates) {
        this(
                argumentIndex,
                role,
                sourceName,
                normalizedName,
                status,
                selectedEntityId,
                confidence,
                reasonCodes,
                candidates,
                null);
    }

    /** How the decision was reached, separate from its status (REL-35). */
    public EntityResolutionMethod method() {
        return EntityResolutionMethod.of(reasonCodes);
    }

    public MentionEntityResolution {
        if (argumentIndex < 0) {
            throw new IllegalArgumentException("argumentIndex must not be negative");
        }
        Objects.requireNonNull(role, "role must not be null");
        sourceName = requireText(sourceName, "sourceName");
        normalizedName = requireText(normalizedName, "normalizedName");
        Objects.requireNonNull(status, "status must not be null");
        selectedEntityId = Objects.requireNonNull(selectedEntityId, "selectedEntityId must not be null");
        if (!Double.isFinite(confidence) || confidence < 0.0 || confidence > 1.0) {
            throw new IllegalArgumentException("confidence must be finite and between 0 and 1");
        }
        reasonCodes = List.copyOf(Objects.requireNonNull(reasonCodes, "reasonCodes must not be null"));
        candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates must not be null"));
        if (status == EntityResolutionStatus.AMBIGUOUS && selectedEntityId.isPresent()) {
            throw new IllegalArgumentException("AMBIGUOUS resolution must not select an entity");
        }
        if (status != EntityResolutionStatus.AMBIGUOUS && selectedEntityId.isEmpty()) {
            throw new IllegalArgumentException(status + " resolution must select an entity");
        }
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        var stripped = value.strip();
        if (stripped.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return stripped;
    }
}
