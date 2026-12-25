package dev.vlfors.chainnews.events.internal.application.port;

import java.util.Collection;
import java.util.UUID;

/**
 * REL-65: whether catalog entities belong to the same asset family — linked directly or through one common
 * entity by {@code UNDERLYING_ASSET_OF} or {@code ISSUER_OF} (crude oil ↔ Brent ↔ WTI, issuer ↔ its stock).
 * {@code SUBSIDIARY_OF} is not a family: Google and Alphabet stay different participants.
 */
public interface EntityRelationReader {
    EntityRelationReader NONE = (left, right) -> false;

    /** True when some entity of {@code left} and some entity of {@code right} are in the same family. */
    boolean related(Collection<UUID> left, Collection<UUID> right);
}
