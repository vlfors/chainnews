package dev.vlfors.chainnews.validation.internal.adapter.persistence;

import dev.vlfors.chainnews.PostgresExportSnapshots;
import dev.vlfors.chainnews.validation.hypotheses.RelationHypothesisExport;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.PlatformTransactionManager;
import jakarta.annotation.PreDestroy;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;

/** PostgreSQL source-of-truth export of every current hypothesis, including pending policy state. */
@Repository
class JdbcRelationHypothesisExport implements RelationHypothesisExport {
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final PostgresExportSnapshots exports;

    JdbcRelationHypothesisExport(
            JdbcClient jdbc,
            ObjectMapper objectMapper,
            DataSource dataSource,
            PlatformTransactionManager transactions,
            @Value("${chainnews.validation.hypothesis-export.idle-ttl:PT10M}") Duration idleTtl,
            @Value("${chainnews.validation.hypothesis-export.max-open:2}") int maxOpen) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.exports = new PostgresExportSnapshots(dataSource, jdbc, transactions, idleTtl, maxOpen, Clock.systemUTC());
    }

    @Override
    public List<Item> latest() {
        return query("h.hypothesis_id > :id", new UUID(0, 0), Integer.MAX_VALUE);
    }

    @Override
    public Optional<Item> find(UUID hypothesisId) {
        return query("h.hypothesis_id = :id", hypothesisId, 1).stream().findFirst();
    }

    @Override
    public Handle open() {
        var opened = exports.open();
        return new Handle(opened.exportId(), opened.watermark(), opened.openedAt(), opened.expiresAt());
    }

    @Override
    public Page read(String exportId, String cursor, int pageSize) {
        if (pageSize <= 0 || pageSize > MAX_PAGE_SIZE) throw new IllegalArgumentException("page size out of bounds");
        var position = ExportCursor.decode(exportId, cursor);
        var watermark = exports.describe(exportId).watermark();
        return exports.read(exportId, () -> {
            var rows = query("h.hypothesis_id > :id", position.after(), pageSize + 1);
            var more = rows.size() > pageSize;
            var items = more ? rows.subList(0, pageSize) : rows;
            return new Page(
                    exportId,
                    watermark,
                    items,
                    more ? ExportCursor.encode(exportId, items.getLast().hypothesisId()) : null);
        });
    }

    @Override
    public void close(String exportId) {
        exports.close(exportId);
    }

    @PreDestroy
    void closeExports() {
        exports.close();
    }

    private List<Item> query(String predicate, UUID id, int limit) {
        return jdbc.sql("""
                SELECT h.hypothesis_id, COALESCE(d.candidate_id, discovery.candidate_id) AS candidate_id,
                    h.source_event_id, h.target_event_id, COALESCE(discovery.origin, 'SEARCH') AS origin,
                    (relation.status = 'ACTIVE') AS active, h.revision AS hypothesis_version,
                    d.input_fingerprint, report.report #>> '{facts,assessmentConclusion}' AS analysis_conclusion,
                    h.latest_decision_id, h.latest_decision_version, h.status, h.updated_at, d.outcome, d.authority,
                    d.reason_codes::text AS reason_codes, d.recommended_relation_type, d.accepted_relation_type
                FROM relation_hypotheses h
                LEFT JOIN causal_decisions d ON d.decision_id = h.latest_decision_id
                LEFT JOIN causal_verification_reports report ON report.decision_id = d.decision_id
                LEFT JOIN event_relations relation ON relation.hypothesis_id = h.hypothesis_id
                LEFT JOIN LATERAL (
                    SELECT rd.candidate_id, rd.origin FROM relation_hypothesis_discoveries rd
                    WHERE rd.hypothesis_id = h.hypothesis_id
                      AND (d.candidate_id IS NULL OR rd.candidate_id = d.candidate_id)
                    ORDER BY rd.discovered_at DESC, rd.candidate_id DESC LIMIT 1
                ) discovery ON TRUE
                WHERE %s ORDER BY h.hypothesis_id LIMIT :limit
                """.formatted(predicate))
                .param("id", id)
                .param("limit", limit)
                .query((row, n) -> new Item(
                        row.getObject("hypothesis_id", UUID.class),
                        row.getObject("candidate_id", UUID.class),
                        row.getObject("source_event_id", UUID.class),
                        row.getObject("target_event_id", UUID.class),
                        row.getString("origin"),
                        row.getBoolean("active"),
                        row.getLong("hypothesis_version"),
                        row.getString("input_fingerprint"),
                        row.getString("analysis_conclusion"),
                        row.getObject("latest_decision_id", UUID.class),
                        row.getLong("latest_decision_version"),
                        row.getString("status"),
                        row.getString("outcome"),
                        row.getString("authority"),
                        codes(row.getString("reason_codes")),
                        row.getString("recommended_relation_type"),
                        row.getString("accepted_relation_type"),
                        row.getObject("updated_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    private List<String> codes(String json) {
        return json == null ? List.of() : objectMapper.readValue(json, new TypeReference<List<String>>() {});
    }
}
