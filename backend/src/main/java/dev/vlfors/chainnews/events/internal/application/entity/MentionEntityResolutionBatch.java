package dev.vlfors.chainnews.events.internal.application.entity;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record MentionEntityResolutionBatch(
        UUID runId, UUID mentionId, String algorithmVersion, List<MentionEntityResolution> resolutions) {
    public MentionEntityResolutionBatch {
        Objects.requireNonNull(runId, "runId must not be null");
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(algorithmVersion, "algorithmVersion must not be null");
        if (algorithmVersion.isBlank()) {
            throw new IllegalArgumentException("algorithmVersion must not be blank");
        }
        resolutions = List.copyOf(Objects.requireNonNull(resolutions, "resolutions must not be null"));
    }

    public ConfirmedIdentityFacts confirmedIdentityFacts() {
        var participants = new EnumMap<EventArgumentRole, HashSet<UUID>>(EventArgumentRole.class);
        var locations = new HashSet<UUID>();
        var provisionalIds = new HashSet<UUID>();
        resolutions.stream()
                .filter(result -> result.status() != EntityResolutionStatus.AMBIGUOUS)
                .forEach(result -> {
                    var entityId = result.selectedEntityId().orElseThrow();
                    if (result.status() == EntityResolutionStatus.PROVISIONAL) {
                        provisionalIds.add(entityId);
                    }
                    if (result.role() == EventArgumentRole.LOCATION) {
                        locations.add(entityId);
                    } else {
                        participants
                                .computeIfAbsent(result.role(), ignored -> new HashSet<>())
                                .add(entityId);
                    }
                });
        var immutableParticipants = new EnumMap<EventArgumentRole, Set<UUID>>(EventArgumentRole.class);
        participants.forEach((role, ids) -> immutableParticipants.put(role, Set.copyOf(ids)));
        return new ConfirmedIdentityFacts(
                algorithmVersion, immutableParticipants, Set.copyOf(locations), Set.copyOf(provisionalIds));
    }
}
