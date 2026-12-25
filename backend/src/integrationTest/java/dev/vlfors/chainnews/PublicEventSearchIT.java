package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.PublicEventReader;
import dev.vlfors.chainnews.events.PublicEventReader.Evidence;
import dev.vlfors.chainnews.events.PublicEventReader.Position;
import dev.vlfors.chainnews.events.PublicEventReader.Search;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.util.ClassUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PublicEventSearchIT {

    private static final String READER =
            "dev.vlfors.chainnews.events.internal.adapter.persistence.JdbcPublicEventReader";
    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-01T00:00:00Z");
    private static final Search ALL = new Search(null, null, null, null, null, null);

    @Test
    void searchesCurrentPublicEvidenceAndPagesInStableOrder() {
        try (var postgres = new PostgreSQLContainer(TestcontainersConfiguration.POSTGRES_IMAGE)) {
            postgres.start();
            var dataSource =
                    new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            Flyway.configure().dataSource(dataSource).load().migrate();
            exercise(JdbcClient.create(dataSource));
        }
    }

    static void exercise(JdbcClient jdbc) {
        var current = createEvent(jdbc, "2026-12-01T12:00:00Z", """
                {"time":{"sourceGranularity":"DAY","interval":{"startInclusive":"2026-11-14T00:00:00Z",
                "endExclusive":"2026-11-15T00:00:00Z"}}}
                """);
        var older = createEvent(jdbc, "2026-12-01T11:00:00Z", "{}");
        var visible = attachEvidence(jdbc, current, "approved", "Shipping costs rose");
        attachEvidence(jdbc, older, "approved", "Market digest");
        var hidden = attachEvidence(jdbc, current, "internal", "Confidential title");
        var entity = attachEntity(jdbc, visible.mentionId());

        try (var context = new AnnotationConfigApplicationContext()) {
            TestPropertyValues.of("chainnews.query.public-sources=approved").applyTo(context);
            context.registerBean(JdbcClient.class, () -> jdbc);
            context.register(ClassUtils.resolveClassName(READER, context.getClassLoader()));
            context.refresh();
            var reader = context.getBean(PublicEventReader.class);

            assertThat(reader.validSearchTerms("shipping coinalias market")).isTrue();
            assertThat(reader.validSearchTerms("one two three four five six seven eight nine"))
                    .isFalse();
            assertThat(reader.validSearchTerms("!")).isFalse();

            var matches = reader.search(
                    new Search("market shipping coinalias", "MARKET_MOVEMENT", "OCCURRED", entity, FROM, TO), null, 20);
            assertThat(matches).extracting(PublicEventReader.Event::eventId).containsExactly(current);
            assertThat(matches.getFirst().occurredAt().precision()).isEqualTo("DAY");
            assertThat(matches.getFirst().primaryEntities())
                    .containsExactly(new PublicEventReader.Entity(entity, "Bitcoin"));
            assertThat(reader.search(new Search("confidential", null, null, null, null, null), null, 20))
                    .isEmpty();

            var first = reader.search(ALL, null, 1).getFirst();
            assertThat(first.eventId()).isEqualTo(current);
            assertThat(reader.search(ALL, new Position(first.createdAt(), first.eventId()), 2))
                    .extracting(PublicEventReader.Event::eventId)
                    .containsExactly(older);
            assertThat(reader.visibleEvents(Set.of(current, older))).containsExactlyInAnyOrder(current, older);
            assertThat(reader.publicEvidence(Set.of(visible, hidden))).containsExactly(visible);

            jdbc.sql("UPDATE event_mention_assignment_versions SET current = FALSE WHERE mention_id = :id")
                    .param("id", visible.mentionId())
                    .update();
            assertThat(reader.visibleEvents(Set.of(current))).isEmpty();
            assertThat(reader.publicEvidence(Set.of(visible))).isEmpty();
        }
    }

    private static UUID createEvent(JdbcClient jdbc, String createdAt, String constraints) {
        var id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO events(id, canonical_type, canonical_constraints, lifecycle_status, created_at)
                VALUES (:id, 'MARKET_MOVEMENT', CAST(:constraints AS jsonb), 'OCCURRED', CAST(:created AS timestamptz))
                """)
                .param("id", id)
                .param("constraints", constraints)
                .param("created", createdAt)
                .update();
        return id;
    }

    private static Evidence attachEvidence(JdbcClient jdbc, UUID eventId, String source, String title) {
        var ingestion = UUID.randomUUID();
        var article = UUID.randomUUID();
        var extraction = UUID.randomUUID();
        var mention = UUID.randomUUID();
        var digest = article.toString().replace("-", "").repeat(2);

        jdbc.sql("""
                INSERT INTO news_sources(id, code, display_name, adapter_type)
                VALUES (:id, :source, :source, 'TEST')
                ON CONFLICT (code) DO NOTHING
                """).param("id", UUID.randomUUID()).param("source", source).update();
        jdbc.sql("""
                INSERT INTO ingestion_runs(id, correlation_id, source_id, status, finished_at)
                SELECT :id, :id, source.id, 'COMPLETED', now() FROM news_sources source WHERE source.code = :source
                """).param("id", ingestion).param("source", source).update();
        jdbc.sql("""
                INSERT INTO articles(id, article_key, publisher, canonical_url, title, content,
                                     content_fingerprint, language, published_at)
                VALUES (:id, :digest, 'Publisher', :url, :title, 'Fixture', :digest, 'en', now())
                """)
                .param("id", article)
                .param("digest", digest)
                .param("title", title)
                .param("url", "https://example.test/" + article)
                .update();
        jdbc.sql("""
                INSERT INTO article_deliveries(id, ingestion_run_id, article_id, original_url, outcome)
                VALUES (:id, :run, :article, :url, 'STORED')
                """)
                .param("id", UUID.randomUUID())
                .param("run", ingestion)
                .param("article", article)
                .param("url", "https://example.test/" + article)
                .update();
        jdbc.sql("""
                INSERT INTO event_extraction_runs(id, article_id, content_hash, segmenter_version, extractor_version,
                                                  prompt_version, schema_version, model, mention_count, result)
                VALUES (:id, :article, :digest, 'v1', 'v1', 'v1', 'v1', 'fixture', 1, '{}')
                """)
                .param("id", extraction)
                .param("article", article)
                .param("digest", digest)
                .update();
        jdbc.sql("""
                INSERT INTO event_mentions(id, extraction_run_id, mention_index, event_type, statement, modality,
                                           arguments, event_time, evidence)
                VALUES (:id, :run, 0, 'MARKET_MOVEMENT', 'Fixture', 'OCCURRED', '[]', '{}', '[{}]')
                """).param("id", mention).param("run", extraction).update();
        jdbc.sql("""
                INSERT INTO event_mention_assignments(id, mention_id, event_id, assignment_version,
                                                      resolution_policy_version, active)
                VALUES (:id, :mention, :event, 0, 'v1', TRUE)
                """)
                .param("id", UUID.randomUUID())
                .param("mention", mention)
                .param("event", eventId)
                .update();
        jdbc.sql("""
                INSERT INTO event_mention_assignment_versions(mention_id, assignment_version, state, event_id,
                                                              reason_code, policy_version, material_fingerprint, current)
                VALUES (:mention, 1, 'ASSIGNED', :event, 'FIXTURE', 'v1', :digest, TRUE)
                """)
                .param("mention", mention)
                .param("event", eventId)
                .param("digest", digest)
                .update();
        return new Evidence(mention, article, eventId);
    }

    private static UUID attachEntity(JdbcClient jdbc, UUID mentionId) {
        var entity = UUID.randomUUID();
        var resolution = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO entities(id, entity_type, canonical_name, normalized_name, status, normalization_version)
                VALUES (:id, 'ASSET', 'Bitcoin', 'bitcoin', 'CANONICAL', 'v1')
                """).param("id", entity).update();
        jdbc.sql("""
                INSERT INTO entity_aliases(id, entity_id, alias, normalized_alias, status, normalization_version)
                VALUES (:id, :entity, 'CoinAlias', 'coinalias', 'CONFIRMED', 'v1')
                """).param("id", UUID.randomUUID()).param("entity", entity).update();
        jdbc.sql("""
                INSERT INTO mention_entity_resolution_runs(id, mention_id, algorithm_version, status)
                VALUES (:id, :mention, 'v1', 'COMPLETED')
                """).param("id", resolution).param("mention", mentionId).update();
        jdbc.sql("""
                INSERT INTO mention_entity_resolutions(id, run_id, argument_index, role, source_name, normalized_name,
                                                       status, selected_entity_id, confidence, reason_codes)
                VALUES (:id, :run, 0, 'ASSET', 'Bitcoin', 'bitcoin', 'RESOLVED', :entity, 1.0, '[]')
                """)
                .param("id", UUID.randomUUID())
                .param("run", resolution)
                .param("entity", entity)
                .update();
        return entity;
    }
}
