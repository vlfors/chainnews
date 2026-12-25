package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.analysisresults.CausalEndpointSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalPropositionSnapshot;
import dev.vlfors.chainnews.causality.internal.application.port.OpenCandidateHydrationStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisSnapshotFactory;
import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointReference;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Repository
class JdbcOpenHypothesisSnapshotFactory implements OpenHypothesisSnapshotFactory {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    JdbcOpenHypothesisSnapshotFactory(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public CausalHypothesisSnapshot capture(OpenCandidateHydrationStore.ClaimedCandidate candidate) {
        var source = endpoint(candidate.source());
        var target = endpoint(candidate.target());
        var proposition = proposition(candidate.propositionId(), source, target);
        return CausalHypothesisSnapshot.capture(
                candidate.candidateId(),
                candidate.lifecycleVersion(),
                source,
                target,
                proposition,
                candidate.discoveryChannel(),
                Set.of(candidate.discoveryChannel()),
                sourceClaimIds(candidate.propositionId()));
    }

    private CausalEndpointSnapshot endpoint(CausalEndpointReference reference) {
        var rows = jdbc.sql("""
                SELECT mention.id, run.article_id, run.content_hash, mention.event_type, mention.raw_type_label,
                       mention.statement, mention.modality, mention.arguments::text AS arguments,
                       mention.event_time::text AS event_time, mention.evidence::text AS evidence,
                       normalization.normalization_hash,
                       normalization.normalized_participants::text AS normalized_participants
                FROM event_mentions mention
                JOIN event_extraction_runs run ON run.id=mention.extraction_run_id
                LEFT JOIN LATERAL (
                    SELECT n.normalization_hash, n.normalized_participants
                    FROM event_mention_normalizations n WHERE n.mention_id=mention.id
                    ORDER BY n.created_at DESC LIMIT 1
                ) normalization ON TRUE
                WHERE mention.id IN (:ids)
                ORDER BY mention.created_at, mention.id
                """)
                .param("ids", reference.mentionIds())
                .query((row, number) -> new MentionRow(
                        row.getObject("id", UUID.class),
                        row.getObject("article_id", UUID.class),
                        row.getString("content_hash"),
                        row.getString("event_type"),
                        row.getString("raw_type_label"),
                        row.getString("statement"),
                        row.getString("modality"),
                        row.getString("arguments"),
                        row.getString("event_time"),
                        row.getString("evidence"),
                        row.getString("normalization_hash"),
                        row.getString("normalized_participants")))
                .list();
        if (rows.size() != reference.mentionIds().size()) {
            throw new IllegalStateException("endpoint mention history is incomplete");
        }
        var participants = participants(rows);
        var evidence = evidence(rows);
        var primaryTime = json.readTree(rows.getFirst().eventTime());
        var time = time(primaryTime, rows);
        var sourceContent = sha256(rows.stream()
                .map(row -> row.contentHash() + "|" + row.statement())
                .sorted()
                .reduce("", (left, right) -> left + "|" + right));
        var rawPredicate = rows.stream()
                .map(row -> text(row.rawTypeLabel(), row.eventType()))
                .distinct()
                .reduce((left, right) -> left + " | " + right)
                .orElseThrow();
        var statement = rows.stream()
                .map(MentionRow::statement)
                .distinct()
                .reduce((left, right) -> left + " | " + right)
                .orElseThrow();
        var modality = rows.stream()
                .map(MentionRow::modality)
                .distinct()
                .reduce((left, right) -> left.equals(right) ? left : "POSSIBLE")
                .orElseThrow();
        var versions = new ArrayList<CausalEndpointSnapshot.MaterialVersion>();
        for (var row : rows) {
            versions.add(new CausalEndpointSnapshot.MaterialVersion(
                    "mention:" + row.id(),
                    reference.sourceRevision(),
                    sha256(String.join(
                            "|",
                            row.contentHash(),
                            row.eventType(),
                            row.statement(),
                            row.modality(),
                            row.arguments(),
                            row.eventTime(),
                            row.evidence()))));
            if (row.normalizationHash() != null) {
                versions.add(new CausalEndpointSnapshot.MaterialVersion(
                        "normalization:" + row.id(), 1, row.normalizationHash()));
            }
        }
        return CausalEndpointSnapshot.capture(
                reference.endpointId(),
                CausalEndpointSnapshot.Kind.valueOf(reference.kind().name()),
                reference.mentionIds(),
                reference.eventId(),
                reference.sourceRevision(),
                sourceContent,
                reference.materialFingerprint(),
                rawPredicate,
                statement,
                modality,
                participants,
                time,
                evidence,
                versions);
    }

    private CausalPropositionSnapshot proposition(
            UUID propositionId, CausalEndpointSnapshot source, CausalEndpointSnapshot target) {
        return jdbc.sql("""
                SELECT polarity, hedged, negated, mechanism, evidence::text AS evidence
                FROM event_relation_claims WHERE id=:id
                """)
                .param("id", propositionId)
                .query((row, number) -> {
                    var evidence = json.readTree(row.getString("evidence"));
                    var content = evidence.isArray() && !evidence.isEmpty()
                            ? textOrNull(evidence.get(0), "quote", "text")
                            : null;
                    if (content == null) content = source.statement() + " -> " + target.statement();
                    if (content.length() > 2_000) content = content.substring(0, 2_000);
                    var denied = row.getBoolean("negated") || "DENIES".equals(row.getString("polarity"));
                    var modality = row.getBoolean("hedged")
                            ? CausalPropositionSnapshot.Modality.POSSIBLE
                            : CausalPropositionSnapshot.Modality.OCCURRED;
                    return CausalPropositionSnapshot.capture(
                            CausalPropositionSnapshot.Operator.CONTRIBUTES_TO,
                            denied
                                    ? CausalPropositionSnapshot.Polarity.DENIED
                                    : CausalPropositionSnapshot.Polarity.POSITIVE,
                            modality,
                            List.of(),
                            content);
                })
                .optional()
                .orElseGet(() -> CausalPropositionSnapshot.capture(
                        CausalPropositionSnapshot.Operator.CONTRIBUTES_TO,
                        CausalPropositionSnapshot.Polarity.POSITIVE,
                        CausalPropositionSnapshot.Modality.OCCURRED,
                        List.of(),
                        bounded(source.statement() + " may contribute to " + target.statement())));
    }

    private Set<UUID> sourceClaimIds(UUID propositionId) {
        return jdbc.sql("SELECT 1 FROM event_relation_claims WHERE id=:id")
                        .param("id", propositionId)
                        .query(Integer.class)
                        .optional()
                        .isPresent()
                ? Set.of(propositionId)
                : Set.of();
    }

    private static String bounded(String value) {
        return value.length() <= 2_000 ? value : value.substring(0, 2_000);
    }

    private List<CausalEndpointSnapshot.Participant> participants(List<MentionRow> rows) {
        var result = new ArrayList<CausalEndpointSnapshot.Participant>();
        var keys = new LinkedHashSet<String>();
        for (var row : rows) {
            var normalized = row.normalizedParticipants() == null ? null : json.readTree(row.normalizedParticipants());
            var values = normalized != null && normalized.isArray() && !normalized.isEmpty()
                    ? normalized
                    : json.readTree(row.arguments());
            if (!values.isArray()) continue;
            for (var item : values) {
                var role = textOrNull(item, "rawRoleLabel", "role");
                var literal = textOrNull(item, "normalizedName", "value");
                if (role == null || literal == null) continue;
                var entityText = textOrNull(item, "selectedEntityId");
                UUID entity = uuid(entityText);
                var state = textOrNull(item, "resolutionStatus");
                if (state == null) state = entity == null ? "UNRESOLVED" : "RESOLVED";
                var key = role + "\0" + literal + "\0" + (entity == null ? "-" : entity);
                if (keys.add(key))
                    result.add(new CausalEndpointSnapshot.Participant(role, literal, entity, state, sha256(key)));
            }
        }
        return List.copyOf(result);
    }

    private List<CausalEndpointSnapshot.Evidence> evidence(List<MentionRow> rows) {
        var result = new ArrayList<CausalEndpointSnapshot.Evidence>();
        var keys = new LinkedHashSet<String>();
        for (var row : rows) {
            var items = json.readTree(row.evidence());
            if (!items.isArray()) continue;
            var position = 0;
            for (var item : items) {
                var quote = textOrNull(item, "text", "quote");
                if (quote == null) continue;
                var start = integer(item, "startOffset", 0);
                var end = integer(item, "endOffset", start + quote.length());
                var segment = "mention:" + row.id() + ":" + position++ + ":" + start + ":" + end;
                var fingerprint = sha256(String.join(
                        "|",
                        row.articleId().toString(),
                        row.contentHash(),
                        Integer.toString(start),
                        Integer.toString(end),
                        quote));
                if (keys.add(fingerprint))
                    result.add(new CausalEndpointSnapshot.Evidence(row.articleId(), segment, quote, fingerprint));
            }
        }
        if (result.isEmpty()) throw new IllegalStateException("endpoint has no grounded evidence");
        return List.copyOf(result);
    }

    private CausalEndpointSnapshot.Time time(JsonNode value, List<MentionRow> rows) {
        var expression = textOrNull(value, "expression");
        var start = instant(textOrNull(value, "start"));
        var end = instant(textOrNull(value, "end", "endExclusive"));
        var granularity = text(textOrNull(value, "granularity"), "UNKNOWN");
        var material = rows.stream().map(MentionRow::eventTime).sorted().reduce("", (a, b) -> a + "|" + b);
        return new CausalEndpointSnapshot.Time(expression, start, end, granularity, sha256(material));
    }

    private static String text(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.strip();
    }

    private static String textOrNull(JsonNode node, String... names) {
        if (node == null) return null;
        for (var name : names) {
            var found = node.get(name);
            if (found != null && !found.isNull()) {
                var value = found.asText().strip();
                if (!value.isEmpty()) return value;
            }
        }
        return null;
    }

    private static int integer(JsonNode node, String name, int fallback) {
        var value = node.get(name);
        return value == null || !value.isNumber() ? fallback : value.asInt();
    }

    private static UUID uuid(String value) {
        if (value == null) return null;
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static Instant instant(String value) {
        if (value == null) return null;
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record MentionRow(
            UUID id,
            UUID articleId,
            String contentHash,
            String eventType,
            String rawTypeLabel,
            String statement,
            String modality,
            String arguments,
            String eventTime,
            String evidence,
            String normalizationHash,
            String normalizedParticipants) {}
}
