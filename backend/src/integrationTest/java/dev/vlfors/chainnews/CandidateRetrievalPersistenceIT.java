package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingIdentity;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.port.ActiveEventAssignmentReader;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionCandidateRetriever;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateSearchRequest;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.RetrieveCandidateMentions;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.SourceEmbeddingNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

@SpringBootTest(
        properties = {
            "chainnews.events.retrieval.event-limit=2",
            "chainnews.events.retrieval.mention-pool-limit=10",
            "chainnews.events.retrieval.minimum-similarity=0.70"
        })
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CandidateRetrievalPersistenceIT {

    private static final String REPRESENTATION_VERSION = "representation-v1";
    private static final String PROVIDER = "test-provider";
    private static final String MODEL = "retrieval-test-model";
    private static final String MODEL_VERSION = "retrieval-test-model-v1";

    private final JdbcClient jdbcClient;
    private final RetrieveCandidateMentions retrieveCandidateMentions;
    private final ActiveEventAssignmentReader assignmentReader;
    private final EventMentionCandidateRetriever candidateRetriever;

    @Autowired
    CandidateRetrievalPersistenceIT(
            JdbcClient jdbcClient,
            RetrieveCandidateMentions retrieveCandidateMentions,
            ActiveEventAssignmentReader assignmentReader,
            EventMentionCandidateRetriever candidateRetriever) {
        this.jdbcClient = jdbcClient;
        this.retrieveCandidateMentions = retrieveCandidateMentions;
        this.assignmentReader = assignmentReader;
        this.candidateRetriever = candidateRetriever;
    }

    @Test
    void computesFilteredAndRankedCosineSimilarityInsidePostgres() {
        var runId = saveExtractionRun(6);
        var sourceId = saveMention(runId, 0);
        var identicalId = saveMention(runId, 1);
        var similarId = saveMention(runId, 2);
        var incompatibleId = saveMention(runId, 3);
        var belowThresholdId = saveMention(runId, 4);
        var differentTypeId = saveMention(runId, 5, EventType.FUNDING);

        saveEmbedding(sourceId, hash('1'), MODEL_VERSION, "{1,0,0}");
        saveEmbedding(identicalId, hash('2'), MODEL_VERSION, "{1,0,0}");
        saveEmbedding(similarId, hash('3'), MODEL_VERSION, "{0.8,0.6,0}");
        saveEmbedding(incompatibleId, hash('4'), "another-model-version", "{1,0,0}");
        saveEmbedding(belowThresholdId, hash('5'), MODEL_VERSION, "{0,1,0}");
        saveEmbedding(differentTypeId, hash('7'), MODEL_VERSION, "{1,0,0}");

        var result = retrieveCandidateMentions.execute(identity(sourceId, hash('1')), EventType.ACQUISITION);

        assertThat(result.hits()).hasSize(2);
        assertThat(result.hits().get(0).mentionId()).isEqualTo(identicalId);
        assertThat(result.hits().get(0).similarity()).isEqualTo(1.0);
        assertThat(result.hits().get(0).rank()).isEqualTo(1);
        assertThat(result.hits().get(1).mentionId()).isEqualTo(similarId);
        assertThat(result.hits().get(1).similarity()).isCloseTo(0.8, within(0.000_001));
        assertThat(result.hits().get(1).rank()).isEqualTo(2);
        assertThat(result.hits())
                .extracting(hit -> hit.mentionId())
                .doesNotContain(sourceId, incompatibleId, belowThresholdId, differentTypeId);
    }

    @Test
    void distinguishesMissingSourceEmbeddingFromAnEmptySuccessfulSearch() {
        var missingMentionId = UUID.randomUUID();

        assertThatExceptionOfType(SourceEmbeddingNotFoundException.class)
                .isThrownBy(() ->
                        retrieveCandidateMentions.execute(identity(missingMentionId, hash('6')), EventType.ACQUISITION))
                .withMessage("Source embedding not found for mention: " + missingMentionId);
    }

    @Test
    void unclassifiedFallbackAddsOnlyStrongSemanticParaphrasesOutsideTheBoundedTypeFamily() {
        var runId = saveExtractionRun(4);
        var sourceId = saveUnclassifiedMention(runId, 0, "WHEAT_PRICE_FALL");
        var sameFamilyId = saveUnclassifiedMention(runId, 1, "oil-price-decline");
        var strongParaphraseId = saveUnclassifiedMention(runId, 2, "LOWEST_AVAILABLE_VESSEL_SPACE");
        var weakOtherId = saveUnclassifiedMention(runId, 3, "PORT_CLOSURE");
        saveEmbedding(sourceId, hash('8'), MODEL_VERSION, "{1,0,0}");
        saveEmbedding(sameFamilyId, hash('9'), MODEL_VERSION, "{0.8,0.6,0}");
        saveEmbedding(strongParaphraseId, hash('0'), MODEL_VERSION, "{1,0,0}");
        saveEmbedding(weakOtherId, hash('1'), MODEL_VERSION, "{0.8,0.6,0}");

        var hits = candidateRetriever.findSimilar(new CandidateSearchRequest(
                identity(sourceId, hash('8')),
                null,
                10,
                0.70,
                "bounded-family-test-v1",
                "WHEAT_PRICE_FALL",
                "UNCLASSIFIED",
                1));

        assertThat(hits)
                .extracting(hit -> hit.mentionId())
                .containsExactly(strongParaphraseId, sameFamilyId)
                .doesNotContain(weakOtherId);
    }

    @Test
    void retrievalIgnoresEmbeddingsFromSupersededClassifications() {
        var runId = saveExtractionRun(2);
        var sourceId = saveMention(runId, 0);
        var candidateId = saveMention(runId, 1);
        advanceClassification(sourceId, EventType.ACQUISITION);
        advanceClassification(candidateId, EventType.ACQUISITION);
        saveEmbedding(sourceId, 2, hash('a'), MODEL_VERSION, "{1,0,0}");
        saveEmbedding(candidateId, 1, hash('b'), MODEL_VERSION, "{1,0,0}");
        saveEmbedding(candidateId, 2, hash('c'), MODEL_VERSION, "{0,1,0}");

        var result = retrieveCandidateMentions.execute(identity(sourceId, 2, hash('a')), EventType.ACQUISITION);

        assertThat(result.hits()).extracting(hit -> hit.mentionId()).doesNotContain(candidateId);
        assertThat(result.classificationVersion()).isEqualTo(2);
    }

    @Test
    void readsOneActiveAssignmentSnapshotAndEnforcesItsUniqueness() {
        var runId = saveExtractionRun(2);
        var activeMentionId = saveMention(runId, 0);
        var inactiveMentionId = saveMention(runId, 1);
        var eventId = saveEvent(7);
        saveAssignment(activeMentionId, eventId, 2, true);
        saveAssignment(inactiveMentionId, eventId, 1, false);

        var snapshot =
                assignmentReader.findActiveForMentions(List.of(activeMentionId, inactiveMentionId, UUID.randomUUID()));

        assertThat(snapshot).containsOnlyKeys(activeMentionId);
        assertThat(snapshot.get(activeMentionId)).satisfies(assignment -> {
            assertThat(assignment.eventId()).isEqualTo(eventId);
            assertThat(assignment.assignmentVersion()).isEqualTo(2);
            assertThat(assignment.eventMembershipVersion()).isEqualTo(7);
        });
        assertThatThrownBy(() -> saveAssignment(activeMentionId, eventId, 3, true))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private UUID saveExtractionRun(int mentionCount) {
        var articleId = UUID.randomUUID();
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
                            'Candidate retrieval test',
                            'Candidate retrieval test content',
                            :contentFingerprint,
                            'en',
                            :publishedAt,
                            'PROCESSING'
                        )
                        """)
                .param("id", articleId)
                .param("articleKey", hash(articleId, 'a'))
                .param("canonicalUrl", "https://retrieval.test/" + articleId)
                .param("contentFingerprint", hash('b'))
                .param("publishedAt", OffsetDateTime.parse("2026-10-24T08:00:00Z"))
                .update();

        var runId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_extraction_runs (
                            id,
                            article_id,
                            content_hash,
                            segmenter_version,
                            extractor_version,
                            prompt_version,
                            schema_version,
                            model,
                            mention_count,
                            result
                        )
                        VALUES (
                            :id,
                            :articleId,
                            :contentHash,
                            'segmenter-v1',
                            'extractor-v1',
                            'prompt-v1',
                            'schema-v1',
                            'test-model',
                            :mentionCount,
                            CAST('{}' AS JSONB)
                        )
                        """)
                .param("id", runId)
                .param("articleId", articleId)
                .param("contentHash", hash('c'))
                .param("mentionCount", mentionCount)
                .update();
        return runId;
    }

    private UUID saveMention(UUID runId, int index) {
        return saveMention(runId, index, EventType.ACQUISITION);
    }

    private UUID saveMention(UUID runId, int index, EventType eventType) {
        var mentionId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_mentions (
                            id,
                            extraction_run_id,
                            mention_index,
                            event_type,
                            statement,
                            modality,
                            arguments,
                            event_time,
                            evidence
                        )
                        VALUES (
                            :id,
                            :runId,
                            :mentionIndex,
                            :eventType,
                            :statement,
                            'OCCURRED',
                            CAST('[]' AS JSONB),
                            CAST('{}' AS JSONB),
                            CAST('[{}]' AS JSONB)
                        )
                        """)
                .param("id", mentionId)
                .param("runId", runId)
                .param("mentionIndex", index)
                .param("eventType", eventType.name())
                .param("statement", "Mention " + index)
                .update();
        saveClassification(mentionId, eventType.name(), eventType);
        return mentionId;
    }

    private UUID saveUnclassifiedMention(UUID runId, int index, String rawTypeLabel) {
        var mentionId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_mentions (
                            id, extraction_run_id, mention_index, event_type, raw_type_label,
                            classification_state, statement, modality, arguments, event_time, evidence
                        ) VALUES (
                            :id, :runId, :mentionIndex, NULL, :rawTypeLabel,
                            'UNCLASSIFIED', :statement, 'OCCURRED',
                            CAST('[]' AS JSONB), CAST('{}' AS JSONB), CAST('[{}]' AS JSONB)
                        )
                        """)
                .param("id", mentionId)
                .param("runId", runId)
                .param("mentionIndex", index)
                .param("rawTypeLabel", rawTypeLabel)
                .param("statement", "Unclassified mention " + index)
                .update();
        saveClassification(mentionId, rawTypeLabel, null);
        return mentionId;
    }

    private void saveClassification(UUID mentionId, String rawTypeLabel, EventType mappedType) {
        jdbcClient
                .sql("""
                        INSERT INTO event_mention_classification_versions (
                            mention_id, version, raw_type_label, mapped_event_type, state,
                            reason_code, policy_version, material_fingerprint, supersedes_version, current
                        ) VALUES (
                            :mentionId, 1, :rawTypeLabel, :mappedType, :state,
                            'TEST_FIXTURE', 'test-classification-v1', :fingerprint, NULL, TRUE
                        )
                        """)
                .param("mentionId", mentionId)
                .param("rawTypeLabel", rawTypeLabel)
                .param("mappedType", mappedType == null ? null : mappedType.name(), Types.VARCHAR)
                .param("state", mappedType == null ? "UNCLASSIFIED" : "MAPPED")
                .param("fingerprint", hash(mentionId, 'f'))
                .update();
    }

    private void saveEmbedding(UUID mentionId, String representationHash, String modelVersion, String vector) {
        saveEmbedding(mentionId, 1, representationHash, modelVersion, vector);
    }

    private void saveEmbedding(
            UUID mentionId, long classificationVersion, String representationHash, String modelVersion, String vector) {
        jdbcClient
                .sql("""
                        INSERT INTO event_mention_embeddings (
                            id,
                            mention_id,
                            classification_version,
                            representation_version,
                            representation_hash,
                            representation,
                            provider,
                            model,
                            model_version,
                            dimensions,
                            embedding
                        )
                        VALUES (
                            :id,
                            :mentionId,
                            :classificationVersion,
                            :representationVersion,
                            :representationHash,
                            'test representation',
                            :provider,
                            :model,
                            :modelVersion,
                            3,
                            CAST(:embedding AS REAL[])
                        )
                        """)
                .param("id", UUID.randomUUID())
                .param("mentionId", mentionId)
                .param("classificationVersion", classificationVersion)
                .param("representationVersion", REPRESENTATION_VERSION)
                .param("representationHash", representationHash)
                .param("provider", PROVIDER)
                .param("model", MODEL)
                .param("modelVersion", modelVersion)
                .param("embedding", vector)
                .update();
    }

    private void advanceClassification(UUID mentionId, EventType mappedType) {
        jdbcClient.sql("""
                        UPDATE event_mention_classification_versions
                        SET current = FALSE
                        WHERE mention_id = :mentionId AND current
                        """).param("mentionId", mentionId).update();
        jdbcClient
                .sql("""
                        INSERT INTO event_mention_classification_versions (
                            mention_id, version, raw_type_label, mapped_event_type, state,
                            reason_code, policy_version, material_fingerprint, supersedes_version, current
                        ) VALUES (
                            :mentionId, 2, :rawTypeLabel, :mappedType, 'MAPPED',
                            'TEST_RECLASSIFICATION', 'test-classification-v2', :fingerprint, 1, TRUE
                        )
                        """)
                .param("mentionId", mentionId)
                .param("rawTypeLabel", mappedType.name())
                .param("mappedType", mappedType.name())
                .param("fingerprint", hash(mentionId, 'e'))
                .update();
    }

    private UUID saveEvent(long membershipVersion) {
        var eventId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO events (
                            id,
                            canonical_type,
                            canonical_constraints,
                            membership_version,
                            lifecycle_status
                        )
                        VALUES (
                            :id,
                            'ACQUISITION',
                            CAST('{}' AS JSONB),
                            :membershipVersion,
                            'OCCURRED'
                        )
                        """)
                .param("id", eventId)
                .param("membershipVersion", membershipVersion)
                .update();
        return eventId;
    }

    private void saveAssignment(UUID mentionId, UUID eventId, long assignmentVersion, boolean active) {
        jdbcClient
                .sql("""
                        INSERT INTO event_mention_assignments (
                            id,
                            mention_id,
                            event_id,
                            assignment_version,
                            resolution_policy_version,
                            active,
                            superseded_at
                        )
                        VALUES (
                            :id,
                            :mentionId,
                            :eventId,
                            :assignmentVersion,
                            'event-resolution-policy-v1',
                            :active,
                            CASE
                                WHEN :active THEN NULL
                                ELSE CURRENT_TIMESTAMP
                            END
                        )
                        """)
                .param("id", UUID.randomUUID())
                .param("mentionId", mentionId)
                .param("eventId", eventId)
                .param("assignmentVersion", assignmentVersion)
                .param("active", active)
                .update();
    }

    private static EventMentionEmbeddingIdentity identity(UUID mentionId, String representationHash) {
        return identity(mentionId, 1, representationHash);
    }

    private static EventMentionEmbeddingIdentity identity(
            UUID mentionId, long classificationVersion, String representationHash) {
        return new EventMentionEmbeddingIdentity(
                mentionId,
                classificationVersion,
                REPRESENTATION_VERSION,
                representationHash,
                PROVIDER,
                MODEL,
                MODEL_VERSION);
    }

    private static String hash(char value) {
        return String.valueOf(value).repeat(64);
    }

    private static String hash(UUID seed, char prefix) {
        var suffix = seed.toString().replace("-", "");
        return String.valueOf(prefix).repeat(64 - suffix.length()) + suffix;
    }
}
