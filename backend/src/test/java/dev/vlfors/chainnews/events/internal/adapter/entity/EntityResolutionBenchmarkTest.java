package dev.vlfors.chainnews.events.internal.adapter.entity;

import dev.vlfors.chainnews.events.internal.application.embedding.PersistedEventMention;
import dev.vlfors.chainnews.events.internal.application.entity.CanonicalEntityType;
import dev.vlfors.chainnews.events.internal.application.entity.EntityNameMatchKind;
import dev.vlfors.chainnews.events.internal.application.entity.EntityNameNormalizer;
import dev.vlfors.chainnews.events.internal.application.entity.EntityNameSimilarity;
import dev.vlfors.chainnews.events.internal.application.entity.EntityNameVariant;
import dev.vlfors.chainnews.events.internal.application.entity.EntityResolutionStatus;
import dev.vlfors.chainnews.events.internal.application.entity.EntityRoleTypePolicy;
import dev.vlfors.chainnews.events.internal.application.entity.MentionEntityResolutionBatch;
import dev.vlfors.chainnews.events.internal.application.entity.ResolveMentionEntities;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgument;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.port.EntityResolutionStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * REL-33 (RFC ENTITY ENT-02): the entity gold set run through the deterministic resolver against the shipped
 * catalog. No LLM calls. Exactly the cases marked {@code knownIssue} may be wrong, so a new false merge, a new
 * false split or a silently fixed known issue fails the test.
 */
class EntityResolutionBenchmarkTest {

    private static final ClassPathResource GOLD = new ClassPathResource("fixtures/entity-benchmark-v2.json");
    private static final UUID PROVISIONAL = new UUID(9, 9);

    private final EntityNameNormalizer normalizer = new EntityNameNormalizer();

    @Test
    void goldSetResolvesAsDocumentedWithNoUnexpectedMergeOrSplit() throws Exception {
        var gold = JsonMapper.builder().build().readTree(GOLD.getContentAsByteArray());
        var catalog = shippedCatalog();
        var variants = variants(catalog);
        var identifiers = identifiers(catalog);
        var idByKey = new HashMap<String, UUID>();
        catalog.entries()
                .forEach(entry -> idByKey.put(
                        key(entry.type().name(), entry.name()), CanonicalEntityCatalogSeeder.requestedId(entry)));
        var keyById = new HashMap<UUID, String>();
        idByKey.forEach((key, id) -> keyById.put(id, key));

        var outcomes = new LinkedHashMap<String, String>();
        var failing = new TreeSet<String>();
        var known = new TreeSet<String>();
        var merges = 0;
        var splits = 0;
        for (var item : gold.path("cases")) {
            var id = item.path("id").asString();
            if (item.has("knownIssue")) known.add(id);
            var resolved = resolve(
                    variants,
                    identifiers,
                    EventArgumentRole.valueOf(item.path("role").asString()),
                    item.path("value").asString());
            var expect = item.path("expect");
            var expected = expect.isString()
                    ? null
                    : idByKey.get(key(
                            expect.path("type").asString(), expect.path("name").asString()));
            if (!expect.isString()) {
                assertThat(expected)
                        .as("gold entity of %s exists in the catalog", id)
                        .isNotNull();
            }
            String outcome;
            if (expected == null) {
                outcome = resolved.isEmpty() ? "OK" : "FALSE_MERGE -> " + keyById.get(resolved.get());
            } else if (resolved.isEmpty()) {
                outcome = "FALSE_SPLIT";
            } else {
                outcome = resolved.get().equals(expected) ? "OK" : "FALSE_MERGE -> " + keyById.get(resolved.get());
            }
            outcomes.put(id, outcome);
            if (!outcome.equals("OK")) failing.add(id);
            if (outcome.startsWith("FALSE_MERGE")) merges++;
            if (outcome.equals("FALSE_SPLIT")) splits++;
        }

        var roots = anchorRoots(catalog);
        for (var group : gold.path("groups")) {
            var a = roots.get(key(
                    group.path("a").path("type").asString(),
                    group.path("a").path("name").asString()));
            var b = roots.get(key(
                    group.path("b").path("type").asString(),
                    group.path("b").path("name").asString()));
            assertThat(a != null && a.equals(b))
                    .as("group %s", group.path("id").asString())
                    .isEqualTo(group.path("sameGroup").asBoolean());
        }

        System.out.printf(
                "ENTITY BENCHMARK %s: cases=%d ok=%d falseMerge=%d falseSplit=%d known=%s%n",
                gold.path("version").asString(),
                outcomes.size(),
                outcomes.size() - failing.size(),
                merges,
                splits,
                known);
        outcomes.forEach((id, outcome) -> {
            if (!outcome.equals("OK")) System.out.println("  " + id + " " + outcome);
        });
        assertThat(failing)
                .as("cases that resolve wrongly (must equal the documented known issues): %s", outcomes)
                .isEqualTo(known);
    }

    @Test
    void theSameTickerOnTwoVenuesNeverMergesAndAVenueDisambiguates() {
        var nyse = UUID.randomUUID();
        var lse = UUID.randomUUID();
        var identifiers = List.of(
                new Identifier(
                        "TICKER",
                        "NYSE",
                        "ABC",
                        new EntityNameVariant(
                                nyse, CanonicalEntityType.ASSET, "ABC Corp", "abc", EntityNameMatchKind.IDENTIFIER)),
                new Identifier(
                        "TICKER",
                        "LSE",
                        "ABC",
                        new EntityNameVariant(
                                lse, CanonicalEntityType.ASSET, "ABC plc", "abc", EntityNameMatchKind.IDENTIFIER)));

        assertThat(resolve(List.of(), identifiers, EventArgumentRole.ASSET, "ABC"))
                .as("shared ticker")
                .isEmpty();
        assertThat(resolve(List.of(), identifiers, EventArgumentRole.ASSET, "NYSE:ABC"))
                .contains(nyse);
        assertThat(resolve(List.of(), identifiers, EventArgumentRole.ASSET, "abc"))
                .as("not upper-case")
                .isEmpty();
    }

    private Optional<UUID> resolve(
            List<EntityNameVariant> variants, List<Identifier> identifiers, EventArgumentRole role, String value) {
        var store = new CatalogStore(variants, identifiers);
        var evidence = new EvidenceReference(new UUID(0, 10), "a".repeat(64), 0, value.length(), value);
        var mention = new EventMention(
                new UUID(0, 10),
                "a".repeat(64),
                EventType.ACQUISITION,
                "Entity benchmark",
                EventModality.OCCURRED,
                null,
                List.of(new EventArgument(role, value, evidence)),
                MentionedTime.unknown(),
                List.of(evidence));
        var mentionId = UUID.randomUUID();
        new ResolveMentionEntities(
                        id -> Optional.of(new PersistedEventMention(id, new UUID(0, 2), mention)),
                        store,
                        normalizer,
                        new EntityNameSimilarity(),
                        new EntityRoleTypePolicy(),
                        "entity-benchmark",
                        0.72,
                        10,
                        5000)
                .execute(mentionId);
        var resolution = store.saved.resolutions().getFirst();
        return resolution.status() == EntityResolutionStatus.RESOLVED
                ? resolution.selectedEntityId()
                : Optional.empty();
    }

    private List<EntityNameVariant> variants(CanonicalEntityCatalogProperties catalog) {
        var result = new ArrayList<EntityNameVariant>();
        for (var entry : catalog.entries()) {
            var id = CanonicalEntityCatalogSeeder.requestedId(entry);
            result.add(new EntityNameVariant(
                    id,
                    entry.type(),
                    entry.name().strip(),
                    normalizer.normalize(entry.name()),
                    EntityNameMatchKind.CANONICAL_NAME));
            for (var alias : entry.allAliases()) {
                result.add(new EntityNameVariant(
                        id,
                        entry.type(),
                        entry.name().strip(),
                        normalizer.normalize(alias),
                        EntityNameMatchKind.CONFIRMED_ALIAS));
            }
        }
        return result;
    }

    private record Identifier(String scheme, String venue, String value, EntityNameVariant variant) {}

    private List<Identifier> identifiers(CanonicalEntityCatalogProperties catalog) {
        var result = new ArrayList<Identifier>();
        for (var entry : catalog.entries()) {
            for (var identifier : entry.identifiers()) {
                var parts = CanonicalEntityCatalogProperties.Entry.parseIdentifier(identifier);
                result.add(new Identifier(
                        parts[0],
                        parts[1],
                        parts[2],
                        new EntityNameVariant(
                                CanonicalEntityCatalogSeeder.requestedId(entry),
                                entry.type(),
                                entry.name().strip(),
                                parts[2],
                                EntityNameMatchKind.IDENTIFIER)));
            }
        }
        return result;
    }

    /** Same walk as the facts view: fund → underlying asset → issuer, subsidiary → parent. */
    private static Map<String, String> anchorRoots(CanonicalEntityCatalogProperties catalog) {
        var parent = new HashMap<String, String>();
        for (var entry : catalog.entries()) {
            if (entry.issuer() != null) parent.put(key("ASSET", entry.name()), key("ORGANIZATION", entry.issuer()));
            if (entry.underlying() != null) parent.put(key("PRODUCT", entry.name()), key("ASSET", entry.underlying()));
            if (entry.parent() != null)
                parent.put(key("ORGANIZATION", entry.name()), key("ORGANIZATION", entry.parent()));
        }
        var related = new HashSet<String>(parent.keySet());
        related.addAll(parent.values());
        var roots = new HashMap<String, String>();
        for (var node : related) {
            var root = node;
            for (var hop = 0; hop < 4 && parent.containsKey(root); hop++) root = parent.get(root);
            roots.put(node, root);
        }
        return roots;
    }

    private static CanonicalEntityCatalogProperties shippedCatalog() throws Exception {
        var environment = new StandardEnvironment();
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yaml"))
                .forEach(environment.getPropertySources()::addLast);
        return Binder.get(environment)
                .bind("chainnews.events.canonical-entities", CanonicalEntityCatalogProperties.class)
                .get();
    }

    private static String key(String type, String name) {
        return type + ":" + name.strip();
    }

    private static final class CatalogStore implements EntityResolutionStore {
        private final List<EntityNameVariant> variants;
        private final List<Identifier> identifiers;
        private MentionEntityResolutionBatch saved;

        private CatalogStore(List<EntityNameVariant> variants, List<Identifier> identifiers) {
            this.variants = variants;
            this.identifiers = identifiers;
        }

        @Override
        public List<EntityNameVariant> findIdentifierVariants(String scheme, String venue, String value) {
            return identifiers.stream()
                    .filter(it -> it.scheme().equals(scheme)
                            && it.value().equals(value)
                            && (venue == null || it.venue().equals(venue)))
                    .map(Identifier::variant)
                    .toList();
        }

        @Override
        public Optional<MentionEntityResolutionBatch> findCompleted(UUID mentionId, String algorithmVersion) {
            return Optional.empty();
        }

        @Override
        public List<EntityNameVariant> findExactNameVariants(String normalizedName) {
            return variants.stream()
                    .filter(variant -> variant.normalizedName().equals(normalizedName))
                    .toList();
        }

        @Override
        public List<EntityNameVariant> findConfirmedNameVariants(int limit) {
            return variants.stream().limit(limit).toList();
        }

        @Override
        public UUID getOrCreateProvisional(
                UUID requestedId, CanonicalEntityType entityType, String sourceName, String normalizedName) {
            return PROVISIONAL;
        }

        @Override
        public void save(MentionEntityResolutionBatch batch) {
            saved = batch;
        }
    }
}
