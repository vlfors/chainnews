package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.PostgresExportSnapshots;
import dev.vlfors.chainnews.causality.modelreviews.CausalModelReviewExport;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.PlatformTransactionManager;
import jakarta.annotation.PreDestroy;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Read-only rebuild export; it exposes only the latest durable review state per hypothesis. */
@Repository
class JdbcCausalModelReviewExport implements CausalModelReviewExport {
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final PostgresExportSnapshots exports;

    JdbcCausalModelReviewExport(
            JdbcClient jdbc,
            ObjectMapper objectMapper,
            DataSource dataSource,
            PlatformTransactionManager transactions,
            @Value("${chainnews.causality.model-review-export.idle-ttl:PT10M}") Duration idleTtl,
            @Value("${chainnews.causality.model-review-export.max-open:2}") int maxOpen) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.exports = new PostgresExportSnapshots(dataSource, jdbc, transactions, idleTtl, maxOpen, Clock.systemUTC());
    }

    @Override
    public List<Item> latest() {
        return readItems(select("review.hypothesis_id > :id", Integer.MAX_VALUE).param("id", new UUID(0, 0)));
    }

    @Override
    public Optional<Item> find(UUID hypothesisId) {
        return readItems(select("review.hypothesis_id = :id", 1).param("id", hypothesisId)).stream()
                .findFirst();
    }

    @Override
    public Handle open() {
        var opened = exports.open();
        return new Handle(opened.exportId(), opened.watermark(), opened.openedAt(), opened.expiresAt());
    }

    @Override
    public Page read(String exportId, String cursor, int pageSize) {
        if (pageSize <= 0 || pageSize > MAX_PAGE_SIZE) throw new IllegalArgumentException("page size out of bounds");
        var after = decode(exportId, cursor);
        var watermark = exports.describe(exportId).watermark();
        return exports.read(exportId, () -> {
            var rows =
                    readItems(select("review.hypothesis_id > :id", pageSize + 1).param("id", after));
            var more = rows.size() > pageSize;
            var items = more ? rows.subList(0, pageSize) : rows;
            return new Page(
                    exportId,
                    watermark,
                    items,
                    more ? encode(exportId, items.getLast().hypothesisId()) : null);
        });
    }

    @Override
    public Map<UUID, Item> findInSnapshot(String exportId, List<UUID> hypothesisIds) {
        if (hypothesisIds.size() > MAX_PAGE_SIZE) throw new IllegalArgumentException("page size out of bounds");
        if (hypothesisIds.isEmpty()) return Map.of();
        return exports.read(
                exportId,
                () ->
                        readItems(select("review.hypothesis_id IN (:ids)", hypothesisIds.size())
                                        .param("ids", hypothesisIds))
                                .stream()
                                .collect(Collectors.toUnmodifiableMap(Item::hypothesisId, Function.identity())));
    }

    @Override
    public void close(String exportId) {
        exports.close(exportId);
    }

    @PreDestroy
    void closeExports() {
        exports.close();
    }

    private JdbcClient.StatementSpec select(String predicate, int limit) {
        return jdbc.sql("""
                SELECT DISTINCT ON (review.hypothesis_id) review.review_id, review.hypothesis_id,
                    review.candidate_id, request.source_event_id, request.target_event_id, review.model_tier,
                    review.model, review.input_fingerprint,
                    (SELECT count(*) FROM causal_model_reviews counted
                     WHERE counted.hypothesis_id = review.hypothesis_id) AS review_count,
                    review.outcome,
                    review.result ->> 'relationType' AS relation_type, review.confidence,
                    review.escalation_reason_codes::text AS escalation_codes,
                    review.decision_reason_codes::text AS decision_codes,
                    review.hard_block_codes::text AS hard_block_codes,
                    review.result -> 'evidenceIds' AS evidence_ids,
                    review.result ->> 'temporalBasis' AS temporal_basis,
                    review.result ->> 'mechanismStatus' AS mechanism_status,
                    review.result ->> 'alternativeCauseAssessment' AS alternative_cause_assessment,
                    review.result ->> 'rationale' AS rationale, review.reviewed_at,
                    EXISTS (SELECT 1 FROM causal_model_review_requests sol
                            WHERE sol.previous_review_id = review.review_id AND sol.next_tier = 'SOL') AS pending_sol
                FROM causal_model_reviews review
                JOIN causal_model_review_requests request ON request.hypothesis_id = review.hypothesis_id
                    AND request.analysis_id = review.analysis_id AND request.candidate_id = review.candidate_id
                WHERE %s
                ORDER BY review.hypothesis_id, review.reviewed_at DESC, review.review_id DESC
                LIMIT :limit
                """.formatted(predicate)).param("limit", limit);
    }

    private List<Item> readItems(JdbcClient.StatementSpec statement) {
        return statement
                .query((row, n) -> new Item(
                        row.getObject("review_id", UUID.class),
                        row.getObject("hypothesis_id", UUID.class),
                        row.getObject("candidate_id", UUID.class),
                        row.getObject("source_event_id", UUID.class),
                        row.getObject("target_event_id", UUID.class),
                        row.getString("model_tier"),
                        row.getString("model"),
                        row.getString("input_fingerprint"),
                        row.getLong("review_count"),
                        row.getString("outcome"),
                        row.getString("relation_type"),
                        row.getObject("confidence", Double.class),
                        codes(row.getString("escalation_codes")),
                        codes(row.getString("decision_codes")),
                        codes(row.getString("hard_block_codes")),
                        codes(row.getString("evidence_ids")),
                        row.getString("temporal_basis"),
                        row.getString("mechanism_status"),
                        row.getString("alternative_cause_assessment"),
                        row.getString("rationale"),
                        row.getObject("reviewed_at", OffsetDateTime.class).toInstant(),
                        row.getBoolean("pending_sol")))
                .list();
    }

    private static UUID decode(String exportId, String cursor) {
        if (cursor == null) return new UUID(0, 0);
        var parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("/", -1);
        if (parts.length != 2 || !parts[0].equals(exportId))
            throw new IllegalArgumentException("cursor does not belong to export");
        return UUID.fromString(parts[1]);
    }

    private static String encode(String exportId, UUID after) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString((exportId + "/" + after).getBytes(StandardCharsets.UTF_8));
    }

    private List<String> codes(String json) {
        return json == null ? List.of() : objectMapper.readValue(json, new TypeReference<List<String>>() {});
    }
}
