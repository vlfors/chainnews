package dev.vlfors.chainnews.events.internal.application.resolution;

import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;

import java.util.Objects;
import java.util.UUID;

/**
 * Versioned input for resolving one persisted mention.
 *
 * <p>Identity facts must contain only canonical IDs confirmed by an upstream
 * entity-resolution boundary. Surface forms must not be promoted here.</p>
 */
public record ResolveEventMentionCommand(
        UUID mentionId,
        String processingVersion,
        ConfirmedIdentityFacts confirmedIdentities,
        boolean activeConcurrentBacklog,
        UUID correlationId,
        UUID causationId) {

    public ResolveEventMentionCommand {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        processingVersion = requireText(processingVersion);
        Objects.requireNonNull(confirmedIdentities, "confirmedIdentities must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
    }

    public ResolveEventMentionCommand(
            UUID mentionId, String processingVersion, ConfirmedIdentityFacts confirmedIdentities) {
        this(mentionId, processingVersion, confirmedIdentities, false, mentionId, mentionId);
    }

    public ResolveEventMentionCommand withProcessingVersion(String value) {
        return new ResolveEventMentionCommand(
                mentionId, value, confirmedIdentities, activeConcurrentBacklog, correlationId, causationId);
    }

    public ResolveEventMentionCommand(
            UUID mentionId,
            String processingVersion,
            ConfirmedIdentityFacts confirmedIdentities,
            boolean activeConcurrentBacklog) {
        this(mentionId, processingVersion, confirmedIdentities, activeConcurrentBacklog, mentionId, mentionId);
    }

    private static String requireText(String value) {
        Objects.requireNonNull(value, "processingVersion must not be null");
        var normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("processingVersion must not be blank");
        }
        return normalized;
    }
}
