package dev.vlfors.chainnews.events.internal.adapter.retrieval;

import dev.vlfors.chainnews.events.internal.application.port.EventMentionCandidateRetriever;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateRetrievalException;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateSearchRequest;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.RetrievedMentionCandidate;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.SourceEmbeddingNotFoundException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.util.List;
import java.util.UUID;

/**
 * Computes cosine similarity inside PostgreSQL over the current REAL[] store.
 *
 * <p><strong>Concurrency practice seam:</strong> this repository is a stateless
 * Spring singleton and supports concurrent read calls. Do not add request
 * state to fields. A later pgvector adapter can replace it behind the same
 * application port.</p>
 */
@Repository
class JdbcCosineEventMentionCandidateRetriever implements EventMentionCandidateRetriever {

    private final JdbcClient jdbcClient;

    JdbcCosineEventMentionCandidateRetriever(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public List<RetrievedMentionCandidate> findSimilar(CandidateSearchRequest request) {
        try {
            var hits = query(request);
            if (hits.isEmpty() && !sourceExists(request)) {
                throw new SourceEmbeddingNotFoundException(
                        request.sourceIdentity().mentionId());
            }
            return hits;
        } catch (SourceEmbeddingNotFoundException exception) {
            throw exception;
        } catch (DataAccessException exception) {
            throw new CandidateRetrievalException(
                    "Candidate retrieval failed for mention "
                            + request.sourceIdentity().mentionId(),
                    exception);
        }
    }

    private List<RetrievedMentionCandidate> query(CandidateSearchRequest request) {
        var identity = request.sourceIdentity();
        return jdbcClient
                .sql("""
                        WITH source AS (
                            SELECT embedding,
                                   dimensions,
                                   provider,
                                   model,
                                   model_version,
                                   representation_version
                            FROM event_mention_embeddings
                            WHERE mention_id = :mentionId
                              AND classification_version = :classificationVersion
                              AND representation_version = :representationVersion
                              AND representation_hash = :representationHash
                              AND provider = :provider
                              AND model = :model
                              AND model_version = :modelVersion
                        ),
                        scored AS (
                            SELECT candidate.mention_id,
                                   score.similarity
                            FROM event_mention_embeddings candidate
                            JOIN event_mentions candidate_mention
                              ON candidate_mention.id = candidate.mention_id
                            JOIN event_mention_classification_versions candidate_classification
                              ON candidate_classification.mention_id = candidate.mention_id
                             AND candidate_classification.current
                             AND candidate_classification.version = candidate.classification_version
                            CROSS JOIN source
                            CROSS JOIN LATERAL (
                                SELECT TRIM(BOTH '_' FROM REGEXP_REPLACE(
                                    UPPER(BTRIM(candidate_mention.raw_type_label)),
                                    '[^A-Z0-9]+', '_', 'g'
                                )) AS value
                            ) candidate_label
                            CROSS JOIN LATERAL (
                                SELECT CASE
                                    WHEN candidate_label.value ~
                                         '(^|_).*PRICE_(INCREASE|RISE|RALLY|JUMP|GAIN|CLIMB|DECLINE|DROP|FALL|SLIDE|PLUNGE)$'
                                        THEN 'MARKET_MOVEMENT'
                                    WHEN candidate_label.value ~
                                         '(^|_).*(PRODUCTION|OUTPUT|SUPPLY)_(CUT|REDUCTION|REMOVAL|HALT|SUSPENSION)(_ANNOUNCEMENT)?$'
                                        THEN 'PRODUCTION_CHANGE'
                                    WHEN candidate_label.value ~
                                         '(^|_).*(FACILITY|BERTH|PORT)_(CLOSURE|CLOSING|SHUTDOWN)$'
                                        THEN 'FACILITY_CLOSURE'
                                    WHEN candidate_label.value ~
                                         '(^|_).*(CHIP_)?EXPORT_(RULE|RULES)_(CHANGE|TIGHTENING|RESTRICTION)$'
                                        THEN 'EXPORT_RULE_CHANGE'
                                    ELSE NULL
                                END AS value
                            ) candidate_family
                            CROSS JOIN LATERAL (
                                SELECT CASE
                                           WHEN aggregates.source_norm_squared = 0.0
                                             OR aggregates.candidate_norm_squared = 0.0
                                           THEN NULL
                                           ELSE GREATEST(
                                               -1.0::DOUBLE PRECISION,
                                               LEAST(
                                                   1.0::DOUBLE PRECISION,
                                                   aggregates.dot_product
                                                   / (
                                                       SQRT(aggregates.source_norm_squared)
                                                       * SQRT(aggregates.candidate_norm_squared)
                                                   )
                                               )
                                           )
                                       END AS similarity
                                FROM (
                                    SELECT SUM(
                                               source_value.value::DOUBLE PRECISION
                                               * candidate_value.value::DOUBLE PRECISION
                                           ) AS dot_product,
                                           SUM(
                                               source_value.value::DOUBLE PRECISION
                                               * source_value.value::DOUBLE PRECISION
                                           ) AS source_norm_squared,
                                           SUM(
                                               candidate_value.value::DOUBLE PRECISION
                                               * candidate_value.value::DOUBLE PRECISION
                                           ) AS candidate_norm_squared
                                    FROM unnest(source.embedding)
                                         WITH ORDINALITY
                                         AS source_value(value, position)
                                    JOIN unnest(candidate.embedding)
                                         WITH ORDINALITY
                                         AS candidate_value(value, position)
                                      USING (position)
                                ) aggregates
                            ) score
                            WHERE candidate.mention_id <> :mentionId
                              -- Mentions of a run replaced by a re-extraction belong to no Event.
                              AND NOT EXISTS (
                                  SELECT 1 FROM event_extraction_run_supersessions supersession
                                  WHERE supersession.superseded_run_id = candidate_mention.extraction_run_id
                              )
                              AND (
                                  (:eventType IS NOT NULL AND candidate_mention.event_type = :eventType)
                                  OR (:eventType IS NULL
                                      AND candidate_mention.event_type IS NULL
                                      AND (
                                          candidate_mention.raw_type_label = :rawTypeLabel
                                          OR candidate_label.value = :normalizedRawTypeLabel
                                          OR (
                                              :classificationState = 'UNCLASSIFIED'
                                              AND candidate_mention.classification_state = 'UNCLASSIFIED'
                                              AND :typeFamily IS NOT NULL
                                              AND candidate_family.value = :typeFamily
                                          )
                                          OR (
                                              :classificationState = 'UNCLASSIFIED'
                                              AND candidate_mention.classification_state = 'UNCLASSIFIED'
                                              AND score.similarity >= :unclassifiedSemanticFallbackMinimumSimilarity
                                          )
                                      ))
                              )
                              AND candidate.provider = source.provider
                              AND candidate.model = source.model
                              AND candidate.model_version = source.model_version
                              AND candidate.representation_version =
                                  source.representation_version
                              AND candidate.dimensions = source.dimensions
                              AND score.similarity IS NOT NULL
                              AND score.similarity >= :minimumSimilarity
                        ),
                        best_per_mention AS (
                            SELECT DISTINCT ON (mention_id)
                                   mention_id,
                                   similarity
                            FROM scored
                            ORDER BY mention_id, similarity DESC
                        )
                        SELECT mention_id,
                               similarity
                        FROM best_per_mention
                        ORDER BY similarity DESC,
                                 mention_id ASC
                        LIMIT :mentionPoolLimit
                        """)
                .param("mentionId", identity.mentionId())
                .param("classificationVersion", identity.classificationVersion())
                .param(
                        "eventType",
                        request.sourceEventType() == null
                                ? null
                                : request.sourceEventType().name(),
                        Types.VARCHAR)
                .param("rawTypeLabel", request.rawTypeLabel())
                .param("normalizedRawTypeLabel", request.normalizedRawTypeLabel(), Types.VARCHAR)
                .param("classificationState", request.classificationState())
                .param("typeFamily", request.unclassifiedTypeFamily(), Types.VARCHAR)
                .param(
                        "unclassifiedSemanticFallbackMinimumSimilarity",
                        request.unclassifiedSemanticFallbackMinimumSimilarity())
                .param("representationVersion", identity.representationVersion())
                .param("representationHash", identity.representationHash())
                .param("provider", identity.provider())
                .param("model", identity.model())
                .param("modelVersion", identity.modelVersion())
                .param("minimumSimilarity", request.minimumSimilarity())
                .param("mentionPoolLimit", request.mentionPoolLimit())
                .query((row, rowNumber) -> new RetrievedMentionCandidate(
                        row.getObject("mention_id", UUID.class), row.getDouble("similarity"), rowNumber + 1))
                .list();
    }

    private boolean sourceExists(CandidateSearchRequest request) {
        var identity = request.sourceIdentity();
        return jdbcClient
                .sql("""
                        SELECT EXISTS (
                            SELECT 1
                            FROM event_mention_embeddings
                            WHERE mention_id = :mentionId
                              AND classification_version = :classificationVersion
                              AND representation_version = :representationVersion
                              AND representation_hash = :representationHash
                              AND provider = :provider
                              AND model = :model
                              AND model_version = :modelVersion
                        )
                        """)
                .param("mentionId", identity.mentionId())
                .param("classificationVersion", identity.classificationVersion())
                .param("representationVersion", identity.representationVersion())
                .param("representationHash", identity.representationHash())
                .param("provider", identity.provider())
                .param("model", identity.model())
                .param("modelVersion", identity.modelVersion())
                .query(Boolean.class)
                .single();
    }
}
