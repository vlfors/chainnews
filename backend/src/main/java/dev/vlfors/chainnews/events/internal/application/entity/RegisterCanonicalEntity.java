package dev.vlfors.chainnews.events.internal.application.entity;

import dev.vlfors.chainnews.events.internal.application.port.CanonicalEntityRegistry;

import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.UUID;

/** Explicit trust boundary for canonical entities and confirmed aliases. */
public final class RegisterCanonicalEntity {

    private final CanonicalEntityRegistry registry;
    private final EntityNameNormalizer normalizer;

    public RegisterCanonicalEntity(CanonicalEntityRegistry registry, EntityNameNormalizer normalizer) {
        this.registry = Objects.requireNonNull(registry);
        this.normalizer = Objects.requireNonNull(normalizer);
    }

    public UUID execute(RegisterCanonicalEntityCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        var aliases = new LinkedHashMap<String, String>();
        command.confirmedAliases().forEach(alias -> aliases.put(alias, normalizer.normalize(alias)));
        return registry.register(
                command.requestedEntityId(),
                command.entityType(),
                command.canonicalName().strip(),
                normalizer.normalize(command.canonicalName()),
                aliases);
    }
}
