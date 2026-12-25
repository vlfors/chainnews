package dev.vlfors.chainnews.validation.internal.adapter.persistence;

import dev.vlfors.chainnews.PostgresExportSnapshots;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveMediatedCausalPathExport;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveMediatedCausalPathExportHandle;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveMediatedCausalPathPage;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPathReader;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.stream.Collectors;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcMediatedCausalPathReader implements MediatedCausalPathReader, ActiveMediatedCausalPathExport {
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final PostgresExportSnapshots exports;

    JdbcMediatedCausalPathReader(
            JdbcClient jdbc,
            ObjectMapper json,
            DataSource dataSource,
            PlatformTransactionManager transactions,
            @Value("${chainnews.validation.path-export.idle-ttl:PT10M}") Duration idleTtl,
            @Value("${chainnews.validation.path-export.max-open:2}") int maxOpen) {
        this.jdbc = jdbc;
        this.json = json;
        this.exports = new PostgresExportSnapshots(dataSource, jdbc, transactions, idleTtl, maxOpen, Clock.systemUTC());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<MediatedCausalPath> find(UUID pathId) {
        return readCurrent("current.path_id=:id", pathId, null);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<MediatedCausalPath> findVersion(UUID pathId, long pathVersion) {
        if (pathVersion <= 0) throw new IllegalArgumentException("pathVersion must be positive");
        return jdbc.sql("""
                SELECT snapshot::text FROM mediated_causal_path_versions
                WHERE path_id=:id AND path_version=:version
                """)
                .param("id", pathId)
                .param("version", pathVersion)
                .query(String.class)
                .optional()
                .map(value -> json.readValue(value, MediatedCausalPath.class));
    }

    @Override
    @Transactional(readOnly = true)
    public List<MediatedCausalPath> findActiveBetween(UUID sourceEventId, UUID targetEventId) {
        return jdbc
                .sql("""
                SELECT history.snapshot::text
                FROM mediated_causal_paths current
                JOIN mediated_causal_path_versions history
                  ON history.path_id=current.path_id AND history.path_version=current.path_version
                WHERE current.source_event_id=:source AND current.target_event_id=:target
                  AND current.status='ACTIVE'
                ORDER BY current.path_id
                """)
                .param("source", sourceEventId)
                .param("target", targetEventId)
                .query(String.class)
                .list()
                .stream()
                .map(value -> json.readValue(value, MediatedCausalPath.class))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<MediatedCausalPath> findForRelation(UUID relationId, long relationVersion) {
        if (relationVersion <= 0) throw new IllegalArgumentException("relationVersion must be positive");
        return readCurrent(
                "current.end_to_end_relation_id=:id AND current.end_to_end_relation_version=:version "
                        + "AND current.status='ACTIVE'",
                relationId,
                relationVersion);
    }

    @Override
    public ActiveMediatedCausalPathExportHandle open() {
        var opened = exports.open();
        return new ActiveMediatedCausalPathExportHandle(
                opened.exportId(), opened.watermark(), opened.openedAt(), opened.expiresAt());
    }

    @Override
    public ActiveMediatedCausalPathPage read(String exportId, String cursor, int pageSize) {
        if (pageSize <= 0 || pageSize > MAX_PAGE_SIZE) throw new IllegalArgumentException("page size out of bounds");
        var position = ExportCursor.decode(exportId, cursor);
        var watermark = exports.describe(exportId).watermark();
        return exports.read(exportId, () -> {
            var rows = jdbc
                    .sql("""
                    SELECT history.snapshot::text
                    FROM mediated_causal_paths current
                    JOIN mediated_causal_path_versions history
                      ON history.path_id=current.path_id AND history.path_version=current.path_version
                    WHERE current.status='ACTIVE' AND current.path_id > :after
                    ORDER BY current.path_id LIMIT :limit
                    """)
                    .param("after", position.after())
                    .param("limit", pageSize + 1)
                    .query(String.class)
                    .list()
                    .stream()
                    .map(value -> json.readValue(value, MediatedCausalPath.class))
                    .toList();
            var hasMore = rows.size() > pageSize;
            var items = hasMore ? rows.subList(0, pageSize) : rows;
            return new ActiveMediatedCausalPathPage(
                    exportId,
                    watermark,
                    items,
                    pageFingerprint(items),
                    hasMore ? ExportCursor.encode(exportId, items.getLast().pathId()) : null);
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

    static String pageFingerprint(List<MediatedCausalPath> items) {
        var value = items.stream()
                .map(path -> path.pathId() + "|" + path.pathVersion() + "|"
                        + path.sourceEventId() + "|" + path.targetEventId() + "|" + path.mediation() + "|"
                        + path.materialFingerprint())
                .collect(Collectors.joining("\n"));
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private Optional<MediatedCausalPath> readCurrent(String predicate, UUID id, Long version) {
        var query = jdbc.sql("""
                SELECT history.snapshot::text
                FROM mediated_causal_paths current
                JOIN mediated_causal_path_versions history
                  ON history.path_id=current.path_id AND history.path_version=current.path_version
                WHERE %s
                ORDER BY current.updated_at DESC,current.path_id
                LIMIT 1
                """.formatted(predicate)).param("id", id);
        if (version != null) query = query.param("version", version);
        return query.query(String.class).optional().map(value -> json.readValue(value, MediatedCausalPath.class));
    }
}
