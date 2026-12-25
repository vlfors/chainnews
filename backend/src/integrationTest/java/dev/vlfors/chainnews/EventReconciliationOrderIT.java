package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.adapter.persistence.JdbcExtractionResultStore;
import dev.vlfors.chainnews.events.internal.application.entity.CanonicalEntityType;
import dev.vlfors.chainnews.events.internal.application.entity.RegisterCanonicalEntity;
import dev.vlfors.chainnews.events.internal.application.entity.RegisterCanonicalEntityCommand;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgument;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTrigger;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractionResult;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairDiagnostics;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.port.ConfirmedIdentityFactsProvider;
import dev.vlfors.chainnews.events.internal.application.port.EventRelationClaimLinkRefresher;
import dev.vlfors.chainnews.events.internal.application.port.ProvisionalEventReader;
import dev.vlfors.chainnews.events.internal.application.resolution.ReconcileProvisionalEvents;
import dev.vlfors.chainnews.events.internal.application.resolution.ResolveEventMention;
import dev.vlfors.chainnews.events.internal.application.resolution.ResolveEventMentionCommand;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * REL-66 property test: the partition of mentions into Events must not depend on the order (or parallelism) in
 * which articles are processed. Extraction is fixed and embeddings are deterministic, so only the order varies.
 * Each run carries its own tag, mapped to an orthogonal embedding, so runs never see each other's mentions.
 *
 * <p>Articles: P states «Acme acquired Beta» on Oct 20; R and R2 restate it as the cause of a later effect and
 * carry the effect's date (Oct 24); Q is a different, earlier acquisition (Sep 1) that must stay separate.</p>
 */
@SpringBootTest(
        properties = {
            "chainnews.events.embedding.enabled=true",
            "chainnews.events.embedding.provider=ollama",
            "chainnews.events.embedding.model=test-embed-model",
            "chainnews.events.embedding.model-version=test-embed-model-v1",
            "chainnews.events.embedding.expected-dimensions=" + EventReconciliationOrderIT.DIMENSIONS,
            "chainnews.events.embedding.timeout=5s",
            "chainnews.events.retrieval.event-limit=10",
            "chainnews.events.retrieval.mention-pool-limit=100",
            "chainnews.events.retrieval.minimum-similarity=0.70"
        })
@Import({TestcontainersConfiguration.class, EventReconciliationOrderIT.EmbeddingTestConfiguration.class})
@ActiveProfiles("test")
class EventReconciliationOrderIT {
    static final int DIMENSIONS = 64;
    private static final String VERSION = "order-property-v1";
    private static final Pattern RUN_TAG = Pattern.compile("run(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final AtomicInteger RUNS = new AtomicInteger();
    private static final List<String> ARTICLES = List.of("P", "R", "R2", "Q");
    /** Expected partition: the primary and its two restatements are one Event; the earlier deal is another. */
    private static final Set<Set<String>> EXPECTED = Set.of(Set.of("P", "R", "R2"), Set.of("Q"));

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JdbcExtractionResultStore extractionStore;

    @Autowired
    private ResolveEventMention resolver;

    @Autowired
    private RegisterCanonicalEntity registerCanonicalEntity;

    @Autowired
    private ConfirmedIdentityFactsProvider identities;

    @Autowired
    private ProvisionalEventReader provisionalEvents;

    @Autowired
    private EventRelationClaimLinkRefresher relationLinks;

    private static volatile boolean entitiesRegistered;

    @Test
    void withoutReconciliationARestatementBeforeItsSourceSplitsTheEvent() {
        var partition = process(List.of("R", "P", "Q", "R2"), false, 1);
        assertThat(partition).isNotEqualTo(EXPECTED);
    }

    @Test
    void everySequentialOrderYieldsTheSamePartition() {
        var results = new HashMap<List<String>, Set<Set<String>>>();
        for (var order : permutations(ARTICLES)) {
            results.put(order, process(order, true, 1));
        }
        assertThat(results)
                .allSatisfy((order, partition) ->
                        assertThat(partition).as("order %s", order).isEqualTo(EXPECTED));
    }

    @Test
    void parallelProcessingYieldsTheSamePartition() {
        var random = new Random(66);
        for (var attempt = 0; attempt < 6; attempt++) {
            var order = new ArrayList<>(ARTICLES);
            Collections.shuffle(order, random);
            assertThat(process(order, true, 2)).as("parallel order %s", order).isEqualTo(EXPECTED);
        }
    }

    private Set<Set<String>> process(List<String> order, boolean reconcile, int threads) {
        registerEntitiesOnce();
        var run = RUNS.incrementAndGet();
        var mentions = new HashMap<String, UUID>();
        for (var label : ARTICLES) {
            mentions.put(label, saveArticle(label, run));
        }
        var reconciler = new ReconcileProvisionalEvents(resolver, provisionalEvents, identities, relationLinks);
        var executor = Executors.newFixedThreadPool(threads);
        try {
            var futures = order.stream()
                    .map(label -> executor.submit(() -> {
                        var mentionId = mentions.get(label);
                        resolver.execute(new ResolveEventMentionCommand(
                                mentionId, VERSION, identities.findForMention(mentionId)));
                        var effectMentionId = propositionEffect(mentionId);
                        if (effectMentionId != null) {
                            resolver.execute(new ResolveEventMentionCommand(
                                    effectMentionId, VERSION, identities.findForMention(effectMentionId)));
                        }
                        if (reconcile) {
                            reconciler.afterResolution(mentionId, VERSION, UUID.randomUUID());
                            if (effectMentionId != null) {
                                reconciler.afterResolution(effectMentionId, VERSION, UUID.randomUUID());
                            }
                        }
                        return null;
                    }))
                    .toList();
            for (var future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
            if (reconcile && threads > 1) {
                // After parallel resolution every mention re-checks once more, as its post-commit trigger would.
                for (var label : order) {
                    var causeMentionId = mentions.get(label);
                    reconciler.afterResolution(causeMentionId, VERSION, UUID.randomUUID());
                    var effectMentionId = propositionEffect(causeMentionId);
                    if (effectMentionId != null) {
                        reconciler.afterResolution(effectMentionId, VERSION, UUID.randomUUID());
                    }
                }
            }
            if (reconcile) {
                assertThat(canonicalPropositions(mentions.values()))
                        .as("every restated proposition follows reconciliation to canonical events")
                        .withFailMessage(() -> propositionDiagnostics(mentions.values()))
                        .isEqualTo(2);
            }
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        } finally {
            executor.shutdownNow();
        }
        return partition(mentions);
    }

    private UUID propositionEffect(UUID causeMentionId) {
        return jdbc.sql("""
                        SELECT effect_mention_id FROM event_relation_claims
                        WHERE cause_mention_id = :id AND contract_version = 2
                        """)
                .param("id", causeMentionId)
                .query(UUID.class)
                .optional()
                .orElse(null);
    }

    private int canonicalPropositions(Collection<UUID> causeMentionIds) {
        return jdbc.sql("""
                        SELECT count(DISTINCT claim.id)
                        FROM event_relation_claims claim
                        JOIN event_mention_assignments cause
                          ON cause.mention_id = claim.cause_mention_id AND cause.active
                        JOIN event_mention_assignments effect
                          ON effect.mention_id = claim.effect_mention_id AND effect.active
                        JOIN event_relation_proposition_links link
                          ON link.cause_event_id = cause.event_id
                         AND link.effect_event_id = effect.event_id
                         AND link.status = 'ACTIVE'
                         AND claim.id = ANY(link.proposition_ids)
                        WHERE claim.cause_mention_id IN (:ids)
                          AND claim.contract_version = 2
                        """)
                .param("ids", List.copyOf(causeMentionIds))
                .query(Integer.class)
                .single();
    }

    private String propositionDiagnostics(Collection<UUID> causeMentionIds) {
        return jdbc.sql("""
                        SELECT claim.id::text || ':cause=' || COALESCE(cause.event_id::text, 'none')
                            || ':effect=' || COALESCE(effect.event_id::text, 'none')
                            || ':links=' || COALESCE(string_agg(link.proposition_ids::text, ','), 'none')
                        FROM event_relation_claims claim
                        LEFT JOIN event_mention_assignments cause
                          ON cause.mention_id = claim.cause_mention_id AND cause.active
                        LEFT JOIN event_mention_assignments effect
                          ON effect.mention_id = claim.effect_mention_id AND effect.active
                        LEFT JOIN event_relation_proposition_links link
                          ON link.cause_event_id = cause.event_id AND link.effect_event_id = effect.event_id
                         AND link.status = 'ACTIVE'
                        WHERE claim.cause_mention_id IN (:ids) AND claim.contract_version = 2
                        GROUP BY claim.id, cause.event_id, effect.event_id
                        ORDER BY claim.id
                        """)
                .param("ids", List.copyOf(causeMentionIds))
                .query(String.class)
                .list()
                .toString();
    }

    private Set<Set<String>> partition(Map<String, UUID> mentions) {
        var byEvent = new HashMap<UUID, Set<String>>();
        mentions.forEach((label, mentionId) -> jdbc.sql(
                        "SELECT event_id FROM event_mention_assignments WHERE mention_id = :id AND active")
                .param("id", mentionId)
                .query(UUID.class)
                .optional()
                .ifPresentOrElse(
                        event -> byEvent.computeIfAbsent(event, ignored -> new TreeSet<>())
                                .add(label),
                        () -> byEvent.put(UUID.randomUUID(), new TreeSet<>(Set.of(label + ":unassigned")))));
        return byEvent.values().stream().map(Set::copyOf).collect(Collectors.toSet());
    }

    /** Saves one article; returns the id of its ACQUISITION mention. */
    private UUID saveArticle(String label, int run) {
        var articleId = UUID.randomUUID();
        var restated = label.startsWith("R");
        var date = switch (label) {
            case "P" -> "2026-10-20";
            case "Q" -> "2026-09-01";
            default -> "2026-10-24";
        };
        var text = restated
                ? "Beta shares rose run" + run + " on " + date + " after Acme acquired Beta."
                : "Acme acquired Beta run" + run + " on " + date + ".";
        jdbc.sql("""
                        INSERT INTO articles (id, article_key, publisher, canonical_url, title, content,
                            content_fingerprint, language, published_at, processing_state)
                        VALUES (:id, :key, 'Order test', :url, 'Order test', :content, :fingerprint, 'en',
                            :publishedAt, 'PROCESSING')
                        """)
                .param("id", articleId)
                .param("key", hash(articleId, 'a'))
                .param("url", "https://order.test/" + articleId)
                .param("content", text)
                .param("fingerprint", hash(articleId, 'b'))
                .param("publishedAt", OffsetDateTime.parse(date + "T08:00:00Z").plusDays(restated ? 1 : 0))
                .update();
        var contentHash = "c".repeat(64);
        var evidence = new EvidenceReference(articleId, contentHash, 0, text.length(), text);
        var cause = new EventMention(
                articleId,
                contentHash,
                EventType.ACQUISITION,
                "Acme acquired Beta run" + run + ".",
                EventModality.OCCURRED,
                new EventTrigger("acquired", evidence),
                List.of(
                        new EventArgument(EventArgumentRole.BUYER, "Acme", evidence),
                        new EventArgument(EventArgumentRole.TARGET, "Beta", evidence)),
                new MentionedTime(date, EventTimeKind.EXACT, TimeGranularity.DAY, date, null, evidence),
                List.of(evidence));
        var mentions = new ArrayList<>(List.of(cause));
        if (restated) {
            mentions.add(new EventMention(
                    articleId,
                    contentHash,
                    EventType.MARKET_MOVEMENT,
                    "Beta shares rose run" + run + ".",
                    EventModality.OCCURRED,
                    new EventTrigger("rose", evidence),
                    List.of(new EventArgument(EventArgumentRole.ASSET, "Beta", evidence)),
                    new MentionedTime(date, EventTimeKind.EXACT, TimeGranularity.DAY, date, null, evidence),
                    List.of(evidence)));
        }
        var runId = extractionStore.save(
                UUID.randomUUID(),
                new ExtractionResult(
                        articleId,
                        contentHash,
                        "segmenter-v1",
                        "extractor-v1",
                        "prompt-v1",
                        "schema-v1",
                        "test-model",
                        List.of(),
                        mentions,
                        RequiredRoleRepairDiagnostics.notRequired("repair-v1")));
        var ids = jdbc.sql("SELECT id FROM event_mentions WHERE extraction_run_id = :runId ORDER BY mention_index")
                .param("runId", runId)
                .query(UUID.class)
                .list();
        if (restated) {
            jdbc.sql("""
                            INSERT INTO event_relation_claims (id, extraction_run_id, claim_index, cause_mention_id,
                                effect_mention_id, kind, cue, attribution, hedged, negated, evidence,
                                contract_version, author_presents_as_explanation, polarity,
                                extractor_contract_version)
                            VALUES (:id, :runId, 0, :cause, :effect, NULL, NULL, 'AUTHOR', FALSE, FALSE,
                                CAST('[{"segmentId":"P001","quote":"after"}]' AS JSONB),
                                2, TRUE, 'SUPPORTS', 'relation-proposition-v2')
                            """)
                    .param("id", UUID.randomUUID())
                    .param("runId", runId)
                    .param("cause", ids.get(0))
                    .param("effect", ids.get(1))
                    .update();
        }
        return ids.get(0);
    }

    private void registerEntitiesOnce() {
        if (entitiesRegistered) return;
        synchronized (EventReconciliationOrderIT.class) {
            if (entitiesRegistered) return;
            registerCanonicalEntity.execute(new RegisterCanonicalEntityCommand(
                    new UUID(0, 6601), CanonicalEntityType.ORGANIZATION, "Acme Holdings", Set.of("Acme")));
            registerCanonicalEntity.execute(new RegisterCanonicalEntityCommand(
                    new UUID(0, 6602), CanonicalEntityType.ORGANIZATION, "Beta Group", Set.of("Beta")));
            entitiesRegistered = true;
        }
    }

    private static List<List<String>> permutations(List<String> items) {
        if (items.size() <= 1) return List.of(items);
        var result = new ArrayList<List<String>>();
        for (var head : items) {
            var rest = new ArrayList<>(items);
            rest.remove(head);
            for (var tail : permutations(rest)) {
                var order = new ArrayList<String>();
                order.add(head);
                order.addAll(tail);
                result.add(order);
            }
        }
        return result;
    }

    private static String hash(UUID seed, char prefix) {
        var suffix = seed.toString().replace("-", "");
        return String.valueOf(prefix).repeat(64 - suffix.length()) + suffix;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class EmbeddingTestConfiguration {
        /** One-hot vector per run tag: mentions of one run are identical, different runs are orthogonal. */
        @Bean
        @Primary
        EmbeddingModel embeddingModel() {
            var model = mock(EmbeddingModel.class);
            when(model.call(ArgumentMatchers.any(EmbeddingRequest.class))).thenAnswer(invocation -> {
                EmbeddingRequest request = invocation.getArgument(0);
                var matcher = RUN_TAG.matcher(String.join(" ", request.getInstructions()));
                var vector = new float[DIMENSIONS];
                vector[matcher.find() ? Integer.parseInt(matcher.group(1)) % DIMENSIONS : 0] = 1.0F;
                return new EmbeddingResponse(
                        List.of(new Embedding(vector, 0)),
                        new EmbeddingResponseMetadata("test-embedding-model", new DefaultUsage(5, 0)));
            });
            return model;
        }
    }
}
