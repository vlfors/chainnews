package dev.vlfors.chainnews.events.internal.adapter.entity;

import dev.vlfors.chainnews.events.internal.application.entity.CanonicalEntityType;
import dev.vlfors.chainnews.events.internal.application.entity.EntityNameNormalizer;
import dev.vlfors.chainnews.events.internal.application.entity.RegisterCanonicalEntity;
import dev.vlfors.chainnews.events.internal.application.entity.RegisterCanonicalEntityCommand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/**
 * Registers the configured catalog through {@link RegisterCanonicalEntity}. Registration is an
 * idempotent upsert; promoting a provisional entity re-publishes the events that use it.
 */
@Component
@EnableConfigurationProperties(CanonicalEntityCatalogProperties.class)
// REL-40: before the candidate facts bootstrap (@Order(20)), so catalog relations, identifiers and aliases changed
// by a deployment reach the facts of existing Events in the same start, not only after the next restart.
@Order(CanonicalEntityCatalogSeeder.ORDER)
class CanonicalEntityCatalogSeeder implements ApplicationRunner {
    static final int ORDER = 10;

    private static final Logger LOG = LoggerFactory.getLogger(CanonicalEntityCatalogSeeder.class);

    private final RegisterCanonicalEntity registerCanonicalEntity;
    private final CanonicalEntityCatalogProperties properties;
    private final EntityRelationWriter relations;

    CanonicalEntityCatalogSeeder(
            RegisterCanonicalEntity registerCanonicalEntity,
            CanonicalEntityCatalogProperties properties,
            EntityRelationWriter relations) {
        this.registerCanonicalEntity = registerCanonicalEntity;
        this.properties = properties;
        this.relations = relations;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.enabled() || properties.entries().isEmpty()) {
            return;
        }
        diagnostics(properties, new EntityNameNormalizer())
                .forEach(message -> LOG.warn("Canonical entity catalog diagnostic: {}", message));
        var registered = new HashMap<String, UUID>();
        for (var entry : properties.entries()) {
            var id = registerCanonicalEntity.execute(new RegisterCanonicalEntityCommand(
                    requestedId(entry), entry.type(), entry.name(), new LinkedHashSet<>(entry.allAliases())));
            registered.put(key(entry.type(), entry.name()), id);
        }
        var relationCount = 0;
        for (var entry : properties.entries()) {
            var id = registered.get(key(entry.type(), entry.name()));
            if (entry.issuer() != null) {
                relationCount += relate(
                        registered.get(key(CanonicalEntityType.ORGANIZATION, entry.issuer())),
                        id,
                        EntityRelationWriter.ISSUER_OF,
                        entry);
            }
            if (entry.underlying() != null) {
                relationCount += relate(
                        registered.get(key(CanonicalEntityType.ASSET, entry.underlying())),
                        id,
                        EntityRelationWriter.UNDERLYING_ASSET_OF,
                        entry);
            }
            if (entry.parent() != null) {
                relationCount += relate(
                        registered.get(key(CanonicalEntityType.ORGANIZATION, entry.parent())),
                        id,
                        EntityRelationWriter.SUBSIDIARY_OF,
                        entry);
            }
            for (var identifier : entry.identifiers()) {
                var parts = CanonicalEntityCatalogProperties.Entry.parseIdentifier(identifier);
                relations.registerIdentifier(id, parts[0], parts[1], parts[2]);
            }
        }
        LOG.info(
                "Canonical entity catalog registered entries={} relations={}",
                properties.entries().size(),
                relationCount);
    }

    static List<String> diagnostics(CanonicalEntityCatalogProperties properties, EntityNameNormalizer normalizer) {
        var owners = new LinkedHashMap<String, LinkedHashSet<String>>();
        for (var entry : properties.entries()) {
            var owner = entry.type() + ":" + entry.name().strip();
            var names = new LinkedHashSet<String>();
            names.add(entry.name());
            names.addAll(entry.allAliases());
            for (var name : names) {
                var key = entry.type() + ":" + normalizer.normalize(name);
                owners.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(owner);
            }
        }
        var result = new ArrayList<String>();
        owners.forEach((key, entries) -> {
            if (entries.size() > 1) {
                result.add("normalized name " + key + " is owned by " + entries);
            }
        });
        return List.copyOf(result);
    }

    private int relate(UUID from, UUID to, String type, CanonicalEntityCatalogProperties.Entry entry) {
        if (from == null) {
            LOG.warn("Canonical entity catalog diagnostic: {} of {} names no catalog entry", type, entry.name());
            return 0;
        }
        relations.register(from, to, type);
        return 1;
    }

    private static String key(CanonicalEntityType type, String name) {
        return type + ":" + name.strip();
    }

    /** Stable per entry, so a fresh database gets the same IDs on every start. */
    static UUID requestedId(CanonicalEntityCatalogProperties.Entry entry) {
        return UUID.nameUUIDFromBytes(
                ("canonical-entity:" + entry.type() + ":" + entry.name().strip()).getBytes(StandardCharsets.UTF_8));
    }
}
