package dev.vlfors.chainnews.validation.acceptedrelations;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Current state, exact version and full immutable history of a relation. */
public interface EventRelationReader {
    Optional<EventRelationView> find(UUID relationId);

    Optional<EventRelationView> findVersion(UUID relationId, long relationVersion);

    /** Every version in order; earlier active versions are reported as {@code SUPERSEDED}. */
    List<EventRelationView> history(UUID relationId);
}
