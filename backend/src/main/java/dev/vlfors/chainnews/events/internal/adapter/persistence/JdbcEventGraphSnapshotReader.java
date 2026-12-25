package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.PostgresExportSnapshots;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFacts;
import dev.vlfors.chainnews.events.graphprojection.EventGraphExportHandle;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotExport;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotPage;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotReader;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Builds safe graph snapshots inside the events boundary. */
@Component
public class JdbcEventGraphSnapshotReader implements EventGraphSnapshotReader, EventGraphSnapshotExport {
    private final JdbcClient jdbc;
    private final CanonicalEventFactsView factsView;
    private final JdbcEventGraphSnapshotHistory history;
    private final PostgresExportSnapshots exports;

    JdbcEventGraphSnapshotReader(
            JdbcClient jdbc,
            CanonicalEventFactsView factsView,
            JdbcEventGraphSnapshotHistory history,
            DataSource dataSource,
            PlatformTransactionManager transactions,
            @Value("${chainnews.events.graph-export.idle-ttl:PT10M}") Duration idleTtl,
            @Value("${chainnews.events.graph-export.max-open:2}") int maxOpen) {
        this.jdbc = jdbc;
        this.factsView = factsView;
        this.history = history;
        this.exports = new PostgresExportSnapshots(dataSource, jdbc, transactions, idleTtl, maxOpen, Clock.systemUTC());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<EventGraphSnapshot> findLatest(UUID eventId) {
        return factsView.find(eventId).map(view -> snapshot(view.facts()));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<EventGraphSnapshot> findVersion(UUID eventId, long snapshotVersion) {
        // Versions published before V25 have no history row; the current version can still be built live.
        return history.find(eventId, snapshotVersion)
                .or(() -> findLatest(eventId).filter(latest -> latest.snapshotVersion() == snapshotVersion));
    }

    @Override
    public EventGraphExportHandle open() {
        var opened = exports.open();
        return new EventGraphExportHandle(opened.exportId(), opened.watermark(), opened.openedAt(), opened.expiresAt());
    }

    @Override
    public EventGraphSnapshotPage read(String exportId, String cursor, int pageSize) {
        if (pageSize <= 0 || pageSize > MAX_PAGE_SIZE) throw new IllegalArgumentException("page size out of bounds");
        var position = ExportCursor.decode(exportId, cursor);
        var watermark = exports.describe(exportId).watermark();
        return exports.read(exportId, () -> {
            var ids = factsView.idsAfter(position.after(), pageSize + 1);
            var hasMore = ids.size() > pageSize;
            var selected = hasMore ? ids.subList(0, pageSize) : ids;
            var snapshots = selected.stream()
                    .map(id -> findLatest(id)
                            .orElseThrow(
                                    () -> new IllegalStateException("Event vanished inside export snapshot: " + id)))
                    .toList();
            return new EventGraphSnapshotPage(
                    exportId,
                    watermark,
                    snapshots,
                    pageFingerprint(snapshots),
                    hasMore ? ExportCursor.encode(exportId, selected.getLast()) : null);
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

    static String pageFingerprint(List<EventGraphSnapshot> items) {
        return fingerprint(items.stream()
                .map(it -> it.event().eventId() + ":" + it.snapshotVersion() + ":" + it.snapshotFingerprint())
                .collect(Collectors.joining("\n")));
    }

    private EventGraphSnapshot snapshot(CanonicalEventFacts facts) {
        var reports = reports(facts.eventId());
        var articles = reports.stream()
                .map(ReportRow::article)
                .distinct()
                .sorted(Comparator.comparing(it -> it.articleId().toString()))
                .toList();
        var sources = articles.stream()
                .map(article -> new EventGraphSnapshot.SourceNode(
                        article.sourceKey(), reportSourceName(reports, article.articleId())))
                .distinct()
                .sorted(Comparator.comparing(EventGraphSnapshot.SourceNode::sourceKey))
                .toList();
        var reportEdges = reports.stream()
                .map(row ->
                        new EventGraphSnapshot.ReportEdge(row.article().articleId(), facts.eventId(), row.mentionIds()))
                .toList();
        var mentionRows = mentions(facts.eventId());
        var entities = mentionRows.stream()
                .map(MentionRow::entity)
                .distinct()
                .sorted(Comparator.comparing(it -> it.entityId().toString()))
                .toList();
        var mentionEdges = mentionRows.stream()
                .map(row -> new EventGraphSnapshot.MentionEdge(
                        row.articleId(), row.entity().entityId(), row.mentionId(), facts.eventId(), row.role()))
                .toList();
        var event = new EventGraphSnapshot.EventNode(
                facts.eventId(),
                facts.effectiveTypeLabel(),
                facts.lifecycleStatus().name(),
                facts.timeStart(),
                facts.timeEndExclusive(),
                facts.timeGranularity().name(),
                null,
                null,
                facts.eventFactsVersion(),
                facts.membershipVersion());
        var involves = facts.entities().stream()
                .map(entity -> new EventGraphSnapshot.InvolvesEdge(facts.eventId(), entity.entityId(), entity.role()))
                .distinct()
                .sorted(Comparator.comparing((EventGraphSnapshot.InvolvesEdge it) ->
                                it.entityId().toString())
                        .thenComparing(EventGraphSnapshot.InvolvesEdge::role))
                .toList();
        var fingerprint = fingerprint(
                event, entities, articles, sources, reportEdges, mentionEdges, involves, facts.snapshotVersion());
        return new EventGraphSnapshot(
                event,
                entities,
                articles,
                sources,
                reportEdges,
                mentionEdges,
                involves,
                facts.snapshotVersion(),
                fingerprint);
    }

    private List<ReportRow> reports(UUID eventId) {
        var rows = jdbc.sql("""
                SELECT article.id AS article_id, article.canonical_url, article.title, article.published_at,
                       article.language, article.publisher, mention.id AS mention_id
                FROM event_mention_assignments assignment
                JOIN event_mentions mention ON mention.id = assignment.mention_id
                JOIN event_extraction_runs extraction ON extraction.id = mention.extraction_run_id
                JOIN articles article ON article.id = extraction.article_id
                WHERE assignment.event_id = :eventId AND assignment.active
                ORDER BY article.id, mention.id
                """)
                .param("eventId", eventId)
                .query((row, n) -> new RawReport(
                        row.getObject("article_id", UUID.class),
                        row.getString("canonical_url"),
                        row.getString("title"),
                        row.getObject("published_at", OffsetDateTime.class).toInstant(),
                        row.getString("language"),
                        row.getString("publisher"),
                        row.getObject("mention_id", UUID.class)))
                .list();
        var grouped = new LinkedHashMap<UUID, ReportBuilder>();
        rows.forEach(row -> grouped.computeIfAbsent(row.articleId(), ignored -> new ReportBuilder(row))
                .mentions
                .add(row.mentionId()));
        return grouped.values().stream().map(ReportBuilder::build).toList();
    }

    private List<MentionRow> mentions(UUID eventId) {
        return jdbc.sql("""
                SELECT article.id AS article_id, mention.id AS mention_id, resolution.role,
                       entity.id AS entity_id, entity.entity_type, entity.canonical_name
                FROM event_mention_assignments assignment
                JOIN event_mentions mention ON mention.id = assignment.mention_id
                JOIN event_extraction_runs extraction ON extraction.id = mention.extraction_run_id
                JOIN articles article ON article.id = extraction.article_id
                JOIN LATERAL (
                    SELECT run.id FROM mention_entity_resolution_runs run
                    WHERE run.mention_id = mention.id ORDER BY run.created_at DESC LIMIT 1
                ) latest_resolution_run ON TRUE
                JOIN mention_entity_resolutions resolution
                  ON resolution.run_id = latest_resolution_run.id AND resolution.selected_entity_id IS NOT NULL
                JOIN entities entity ON entity.id = resolution.selected_entity_id
                WHERE assignment.event_id = :eventId AND assignment.active
                ORDER BY article.id, mention.id, entity.id, resolution.role
                """)
                .param("eventId", eventId)
                .query((row, n) -> new MentionRow(
                        row.getObject("article_id", UUID.class),
                        row.getObject("mention_id", UUID.class),
                        row.getString("role"),
                        new EventGraphSnapshot.EntityNode(
                                row.getObject("entity_id", UUID.class),
                                row.getString("entity_type"),
                                row.getString("canonical_name"),
                                1)))
                .list();
    }

    private static String reportSourceName(List<ReportRow> reports, UUID articleId) {
        return reports.stream()
                .filter(row -> row.article().articleId().equals(articleId))
                .map(ReportRow::sourceName)
                .findFirst()
                .orElseThrow();
    }

    private static String sourceKey(String publisher) {
        var key = publisher
                .strip()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-|-$)", "");
        var hash = fingerprint(publisher.strip().toLowerCase(Locale.ROOT)).substring(0, 16);
        return key.isEmpty() ? "publisher-" + hash : key + "-" + hash;
    }

    private static String fingerprint(Object... parts) {
        var value = Arrays.stream(parts).map(String::valueOf).collect(Collectors.joining("\u0000"));
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record RawReport(
            UUID articleId,
            String url,
            String title,
            Instant publishedAt,
            String language,
            String publisher,
            UUID mentionId) {}

    private static final class ReportBuilder {
        private final RawReport row;
        private final LinkedHashSet<UUID> mentions = new LinkedHashSet<>();

        private ReportBuilder(RawReport row) {
            this.row = row;
        }

        private ReportRow build() {
            return new ReportRow(
                    new EventGraphSnapshot.ArticleNode(
                            row.articleId(),
                            row.url(),
                            row.title(),
                            row.publishedAt(),
                            row.language(),
                            sourceKey(row.publisher())),
                    row.publisher(),
                    new ArrayList<>(mentions));
        }
    }

    private record ReportRow(EventGraphSnapshot.ArticleNode article, String sourceName, List<UUID> mentionIds) {}

    private record MentionRow(UUID articleId, UUID mentionId, String role, EventGraphSnapshot.EntityNode entity) {}
}
