package dev.vlfors.chainnews.validation.internal.adapter.persistence;

import dev.vlfors.chainnews.PostgresExportSnapshots;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationExport;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationExportHandle;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationPage;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationReader;
import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationReader;
import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationView;
import dev.vlfors.chainnews.validation.internal.application.casefile.ReadRelationCaseFile;
import dev.vlfors.chainnews.validation.internal.application.decision.FinalVerdictActivation;
import dev.vlfors.chainnews.validation.internal.domain.RelationStatus;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Authoritative read side of accepted relations for graph and query, so they never need direct
 * SQL against validation tables. The export pages one stable snapshot of the active set by relation id.
 */
@Repository
class JdbcAcceptedRelationReader implements EventRelationReader, ActiveEventRelationReader, ActiveEventRelationExport {
    private final JdbcClient jdbc;
    private final PostgresExportSnapshots exports;

    JdbcAcceptedRelationReader(
            JdbcClient jdbc,
            DataSource dataSource,
            PlatformTransactionManager transactions,
            @Value("${chainnews.validation.relation-export.idle-ttl:PT10M}") Duration idleTtl,
            @Value("${chainnews.validation.relation-export.max-open:2}") int maxOpen) {
        this.jdbc = jdbc;
        this.exports = new PostgresExportSnapshots(dataSource, jdbc, transactions, idleTtl, maxOpen, Clock.systemUTC());
    }

    @Override
    public Optional<EventRelationView> find(UUID relationId) {
        return jdbc.sql(relationSelect("r.relation_id = :relationId"))
                .param("relationId", relationId)
                .query((row, n) -> statedView(row))
                .optional();
    }

    @Override
    public Optional<EventRelationView> findVersion(UUID relationId, long relationVersion) {
        return history(relationId).stream()
                .filter(view -> view.relationVersion() == relationVersion)
                .findFirst();
    }

    @Override
    public List<EventRelationView> history(UUID relationId) {
        var versions = jdbc.sql(versionSelect())
                .param("relationId", relationId)
                .query((row, n) -> statedView(row))
                .list();
        var result = new ArrayList<EventRelationView>(versions.size());
        for (int index = 0; index < versions.size(); index++) {
            var view = versions.get(index);
            // An immutable active version is superseded by the existence of any later version.
            var superseded =
                    index < versions.size() - 1 && RelationStatus.ACTIVE.name().equals(view.status());
            result.add(superseded ? withStatus(view, RelationStatus.SUPERSEDED.name()) : view);
        }
        return List.copyOf(result);
    }

    @Override
    public Optional<EventRelationView> activeForHypothesis(UUID hypothesisId) {
        return jdbc.sql(relationSelect("r.hypothesis_id = :hypothesisId AND r.status = 'ACTIVE'"))
                .param("hypothesisId", hypothesisId)
                .query((row, n) -> statedView(row))
                .optional();
    }

    @Override
    public Optional<EventRelationView> activeBetween(UUID sourceEventId, UUID targetEventId) {
        return jdbc.sql(relationSelect(
                        "r.source_event_id = :sourceId AND r.target_event_id = :targetId AND r.status = 'ACTIVE'"))
                .param("sourceId", sourceEventId)
                .param("targetId", targetEventId)
                .query((row, n) -> statedView(row))
                .optional();
    }

    @Override
    public ActiveEventRelationExportHandle open() {
        var opened = exports.open();
        return new ActiveEventRelationExportHandle(
                opened.exportId(), opened.watermark(), opened.openedAt(), opened.expiresAt());
    }

    @Override
    public ActiveEventRelationPage read(String exportId, String cursor, int pageSize) {
        if (pageSize <= 0 || pageSize > MAX_PAGE_SIZE) throw new IllegalArgumentException("page size out of bounds");
        var position = ExportCursor.decode(exportId, cursor);
        var watermark = exports.describe(exportId).watermark();
        return exports.read(exportId, () -> {
            var rows = jdbc.sql(relationSelect("r.status = 'ACTIVE' AND r.relation_id > :after")
                            + " ORDER BY r.relation_id LIMIT :limit")
                    .param("after", position.after())
                    .param("limit", pageSize + 1)
                    .query((row, n) -> statedView(row))
                    .list();
            var hasMore = rows.size() > pageSize;
            var items = hasMore ? rows.subList(0, pageSize) : rows;
            return new ActiveEventRelationPage(
                    exportId,
                    watermark,
                    items,
                    pageFingerprint(items),
                    hasMore ? ExportCursor.encode(exportId, items.getLast().relationId()) : null);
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

    static String pageFingerprint(List<EventRelationView> items) {
        var value = items.stream()
                .map(it -> String.join(
                        "|",
                        it.relationId().toString(),
                        Long.toString(it.relationVersion()),
                        it.sourceEventId().toString(),
                        it.targetEventId().toString(),
                        it.relationType(),
                        it.status(),
                        it.decisionId().toString(),
                        Long.toString(it.decisionVersion()),
                        Double.toString(it.supportScore()),
                        it.scoreKind(),
                        it.decisionPolicyVersion(),
                        it.validFrom().toString(),
                        it.mediation()))
                .collect(Collectors.joining("\n"));
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static EventRelationView withStatus(EventRelationView view, String status) {
        return new EventRelationView(
                view.relationId(),
                view.relationVersion(),
                view.hypothesisId(),
                view.sourceEventId(),
                view.targetEventId(),
                view.relationType(),
                status,
                view.decisionId(),
                view.decisionVersion(),
                view.analysisId(),
                view.supportScore(),
                view.scoreKind(),
                view.scoringPolicyVersion(),
                view.decisionPolicyVersion(),
                view.validFrom(),
                view.validUntil(),
                view.supersedesVersion(),
                view.evidenceLevel(),
                view.finalVerdictVersion(),
                view.mediation());
    }

    private static String relationSelect(String where) {
        return """
                SELECT r.*, d.evidence_level AS stated_evidence_level,
                       COALESCE((SELECT path.mediation FROM mediated_causal_paths path
                           WHERE path.end_to_end_relation_id=r.relation_id
                             AND path.end_to_end_relation_version=r.relation_version
                             AND path.status='ACTIVE'
                           ORDER BY path.updated_at DESC, path.path_id LIMIT 1), 'UNKNOWN') AS relation_mediation
                FROM event_relations r
                LEFT JOIN causal_decisions d ON d.decision_id = r.decision_id
                WHERE %s
                """.formatted(where);
    }

    private static String versionSelect() {
        return """
                SELECT r.*, d.evidence_level AS stated_evidence_level,
                       COALESCE((SELECT path.mediation FROM mediated_causal_paths path
                           WHERE path.end_to_end_relation_id=r.relation_id
                             AND path.end_to_end_relation_version=r.relation_version
                             AND path.status='ACTIVE'
                           ORDER BY path.updated_at DESC, path.path_id LIMIT 1), 'UNKNOWN') AS relation_mediation
                FROM event_relation_versions r
                LEFT JOIN causal_decisions d ON d.decision_id = r.decision_id
                WHERE r.relation_id = :relationId
                ORDER BY r.relation_version
                """;
    }

    private static EventRelationView statedView(ResultSet row) throws SQLException {
        var relation = JdbcCausalDecisionStore.relation(row);
        var level = row.getString("stated_evidence_level");
        Integer verdict = FinalVerdictActivation.VERSION.equals(relation.decisionPolicyVersion()) ? 2 : null;
        var view = ReadRelationCaseFile.view(relation, level, verdict);
        return new EventRelationView(
                view.relationId(),
                view.relationVersion(),
                view.hypothesisId(),
                view.sourceEventId(),
                view.targetEventId(),
                view.relationType(),
                view.status(),
                view.decisionId(),
                view.decisionVersion(),
                view.analysisId(),
                view.supportScore(),
                view.scoreKind(),
                view.scoringPolicyVersion(),
                view.decisionPolicyVersion(),
                view.validFrom(),
                view.validUntil(),
                view.supersedesVersion(),
                view.evidenceLevel(),
                view.finalVerdictVersion(),
                row.getString("relation_mediation"));
    }
}
