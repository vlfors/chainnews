package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.LOCATION;

/**
 * Versioned canonical identities available to deterministic verification.
 *
 * <p>Stable entity IDs belong here; unconfirmed IDs are explicitly listed in
 * {@code provisionalEntityIds}. Missing identities are represented by an
 * absent role or an empty location set. Source strings are never compared as
 * identities.</p>
 */
public record ConfirmedIdentityFacts(
        String resolutionVersion,
        Map<EventArgumentRole, Set<UUID>> participantIdsByRole,
        Set<UUID> locationIds,
        Set<UUID> provisionalEntityIds) {

    /**
     * Entity-resolution versions whose entity IDs may be compared (REL-51). v7 only stops creating entities for
     * descriptive phrases and adds catalog entries; a catalog entry promotes the provisional entity of the same
     * name in place, so an ID produced by both versions means the same entity. Without this, mentions
     * re-resolved under v7 could never attach to, or upgrade, an Event resolved under v6.
     */
    private static final Set<Set<String>> COMPARABLE_VERSIONS =
            Set.of(Set.of("entity-resolution-v6", "entity-resolution-v7", "entity-resolution-v8"));

    /** Whether identities resolved under the two versions may be compared. */
    public static boolean comparable(String left, String right) {
        return left.equals(right)
                || COMPARABLE_VERSIONS.stream().anyMatch(group -> group.contains(left) && group.contains(right));
    }

    public ConfirmedIdentityFacts(
            String resolutionVersion, Map<EventArgumentRole, Set<UUID>> participantIdsByRole, Set<UUID> locationIds) {
        this(resolutionVersion, participantIdsByRole, locationIds, Set.of());
    }

    public ConfirmedIdentityFacts {
        resolutionVersion = requireText(resolutionVersion);
        participantIdsByRole = immutableParticipants(participantIdsByRole);
        locationIds = immutableIds(locationIds, "locationIds");
        provisionalEntityIds =
                provisionalEntityIds == null ? Set.of() : immutableIds(provisionalEntityIds, "provisionalEntityIds");
        var referencedIds = new HashSet<>(locationIds);
        participantIdsByRole.values().forEach(referencedIds::addAll);
        if (!referencedIds.containsAll(provisionalEntityIds)) {
            throw new IllegalArgumentException("provisionalEntityIds must reference an identity fact");
        }
    }

    public boolean hasProvisionalIdentities() {
        return !provisionalEntityIds.isEmpty();
    }

    public Set<UUID> participantIds(EventArgumentRole role) {
        Objects.requireNonNull(role, "role must not be null");
        return participantIdsByRole.getOrDefault(role, Set.of());
    }

    private static Map<EventArgumentRole, Set<UUID>> immutableParticipants(
            Map<EventArgumentRole, Set<UUID>> participants) {
        Objects.requireNonNull(participants, "participantIdsByRole must not be null");
        var copy = new EnumMap<EventArgumentRole, Set<UUID>>(EventArgumentRole.class);
        participants.forEach((role, ids) -> {
            Objects.requireNonNull(role, "participantIdsByRole must not contain a null role");
            if (role == LOCATION) {
                throw new IllegalArgumentException("LOCATION identities must be stored in locationIds");
            }
            var copiedIds = immutableIds(ids, "participant IDs for " + role);
            if (!copiedIds.isEmpty()) {
                copy.put(role, copiedIds);
            }
        });
        return Map.copyOf(copy);
    }

    private static Set<UUID> immutableIds(Set<UUID> ids, String name) {
        Objects.requireNonNull(ids, name + " must not be null");
        for (var id : ids) {
            Objects.requireNonNull(id, name + " must not contain null");
        }
        return Set.copyOf(ids);
    }

    private static String requireText(String value) {
        Objects.requireNonNull(value, "resolutionVersion must not be null");
        var normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("resolutionVersion must not be blank");
        }
        return normalized;
    }
}
