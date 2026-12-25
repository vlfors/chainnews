package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.adapter.persistence.JdbcExtractionResultStore;
import dev.vlfors.chainnews.events.internal.application.embedding.EmbedEventMention;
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
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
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
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(
        properties = {
            "chainnews.events.embedding.enabled=true",
            "chainnews.events.embedding.provider=ollama",
            "chainnews.events.embedding.model=test-embed-model",
            "chainnews.events.embedding.model-version=test-embed-model-v1",
            "chainnews.events.embedding.expected-dimensions=3",
            "chainnews.events.embedding.timeout=5s"
        })
@Import({TestcontainersConfiguration.class, EventMentionEmbeddingPersistenceIT.EmbeddingTestConfiguration.class})
@ActiveProfiles("test")
class EventMentionEmbeddingPersistenceIT {

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final EmbedEventMention embedEventMention;
    private final EmbeddingModel embeddingModel;
    private final ConfirmedIdentityFactsProvider identityFactsProvider;

    @Autowired
    EventMentionEmbeddingPersistenceIT(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            EmbedEventMention embedEventMention,
            EmbeddingModel embeddingModel,
            ConfirmedIdentityFactsProvider identityFactsProvider) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.embedEventMention = embedEventMention;
        this.embeddingModel = embeddingModel;
        this.identityFactsProvider = identityFactsProvider;
    }

    @Test
    void calculatesAndReusesAPersistedMentionEmbedding() {
        var articleId = UUID.randomUUID();
        saveArticle(articleId);
        var result = extractionResult(articleId);
        var runId = new JdbcExtractionResultStore(jdbcClient, objectMapper).save(UUID.randomUUID(), result);
        var mentionId =
                jdbcClient.sql("""
                        SELECT id
                        FROM event_mentions
                        WHERE extraction_run_id = :runId
                        """).param("runId", runId).query(UUID.class).single();

        identityFactsProvider.findForMention(mentionId);
        assertThat(jdbcClient
                        .sql("""
                        SELECT CASE WHEN count(*) = 0 THEN -1 ELSE count(*) FILTER (
                                   WHERE r.method IS NULL OR jsonb_typeof(r.evidence) <> 'object') END
                        FROM mention_entity_resolution_runs run
                        JOIN mention_entity_resolutions r ON r.run_id = run.id
                        WHERE run.mention_id = :mentionId
                        """)
                        .param("mentionId", mentionId)
                        .query(Long.class)
                        .single())
                .as("every stored resolution has a method and an evidence fragment (REL-35)")
                .isZero();
        var first = embedEventMention.execute(mentionId);
        var repeated = embedEventMention.execute(mentionId);

        assertThat(repeated.id()).isEqualTo(first.id());
        assertThat(repeated.vector()).containsExactly(0.25F, -0.5F, 0.75F);
        verify(embeddingModel, times(1)).call(ArgumentMatchers.any());
        assertThat(jdbcClient
                        .sql("SELECT input_tokens FROM event_mention_embeddings WHERE mention_id = :id")
                        .param("id", mentionId)
                        .query(Integer.class)
                        .single())
                .as("provider usage of the embedding call is stored (REL-32)")
                .isEqualTo(12);
        assertThat(jdbcClient
                        .sql("""
                        SELECT dimensions,
                               cardinality(embedding),
                               representation_hash,
                               provider,
                               model_version
                        FROM event_mention_embeddings
                        WHERE mention_id = :mentionId
                        """)
                        .param("mentionId", mentionId)
                        .query((row, number) -> List.of(
                                row.getInt(1), row.getInt(2), row.getString(3), row.getString(4), row.getString(5)))
                        .single())
                .satisfies(values -> {
                    assertThat(values.get(0)).isEqualTo(3);
                    assertThat(values.get(1)).isEqualTo(3);
                    assertThat((String) values.get(2)).matches("[0-9a-f]{64}");
                    assertThat(values.get(3)).isEqualTo("ollama");
                    assertThat(values.get(4)).isEqualTo("test-embed-model-v1");
                });
        assertThat(jdbcClient
                        .sql("""
                        SELECT normalization_version,
                               entity_resolution_version,
                               normalization_hash,
                               normalized_description,
                               jsonb_array_length(normalized_participants),
                               jsonb_array_length(normalized_locations)
                        FROM event_mention_normalizations
                        WHERE mention_id = :mentionId
                        """)
                        .param("mentionId", mentionId)
                        .query((row, number) -> List.of(
                                row.getString(1),
                                row.getString(2),
                                row.getString(3),
                                row.getString(4),
                                row.getInt(5),
                                row.getInt(6)))
                        .single())
                .satisfies(values -> {
                    assertThat(values.get(0)).isEqualTo("event-mention-normalization-v3");
                    assertThat(values.get(1)).isEqualTo("entity-resolution-v8");
                    assertThat((String) values.get(2)).matches("[0-9a-f]{64}");
                    assertThat(values.get(3)).isEqualTo("acme acquired beta");
                    assertThat(values.get(4)).isEqualTo(2);
                    assertThat(values.get(5)).isEqualTo(0);
                });
    }

    private void saveArticle(UUID articleId) {
        jdbcClient
                .sql("""
                        INSERT INTO articles (
                            id,
                            article_key,
                            publisher,
                            canonical_url,
                            title,
                            content,
                            content_fingerprint,
                            language,
                            published_at,
                            processing_state
                        )
                        VALUES (
                            :id,
                            :articleKey,
                            'Test publisher',
                            :canonicalUrl,
                            'Embedding persistence test',
                            :content,
                            :contentFingerprint,
                            'en',
                            :publishedAt,
                            'PROCESSING'
                        )
                        """)
                .param("id", articleId)
                .param("articleKey", hash(articleId, 'a'))
                .param("canonicalUrl", "https://example.test/" + articleId)
                .param("content", evidenceText())
                .param("contentFingerprint", hash(articleId, 'b'))
                .param("publishedAt", OffsetDateTime.parse("2026-10-20T12:00:00Z"))
                .update();
    }

    private static ExtractionResult extractionResult(UUID articleId) {
        var contentHash = "c".repeat(64);
        var text = evidenceText();
        var evidence = new EvidenceReference(articleId, contentHash, 0, text.length(), text);
        var mention = new EventMention(
                articleId,
                contentHash,
                EventType.ACQUISITION,
                "Acme acquired Beta.",
                EventModality.OCCURRED,
                new EventTrigger("acquired", evidence),
                List.of(
                        new EventArgument(EventArgumentRole.BUYER, "Acme", evidence),
                        new EventArgument(EventArgumentRole.TARGET, "Beta", evidence)),
                new MentionedTime("2026-10-20", EventTimeKind.EXACT, TimeGranularity.DAY, "2026-10-20", null, evidence),
                List.of(evidence));
        return new ExtractionResult(
                articleId,
                contentHash,
                "segmenter-v1",
                "extractor-v1",
                "prompt-v1",
                "schema-v1",
                "test-model",
                List.of(),
                List.of(mention),
                RequiredRoleRepairDiagnostics.notRequired("repair-v1"));
    }

    private static String evidenceText() {
        return "Acme acquired Beta on 2026-10-20.";
    }

    private static String hash(UUID seed, char prefix) {
        var suffix = seed.toString().replace("-", "");
        return String.valueOf(prefix).repeat(64 - suffix.length()) + suffix;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class EmbeddingTestConfiguration {

        @Bean
        @Primary
        EmbeddingModel embeddingModel() {
            var model = mock(EmbeddingModel.class);
            when(model.call(ArgumentMatchers.any()))
                    .thenAnswer(invocation -> new EmbeddingResponse(
                            List.of(new Embedding(new float[] {0.25F, -0.5F, 0.75F}, 0)),
                            new EmbeddingResponseMetadata("test-embedding-model", new DefaultUsage(12, 0))));
            return model;
        }
    }
}
