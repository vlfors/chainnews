package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointDiscoveryReader;
import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointReference;
import dev.vlfors.chainnews.events.internal.application.extraction.SpeechActPolicy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Repository
class JdbcCausalEndpointDiscoveryReader implements CausalEndpointDiscoveryReader {
    private static final int BOUNDED_POOL = 500;
    private final JdbcClient jdbc;

    JdbcCausalEndpointDiscoveryReader(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public SearchResult semantic(UUID targetMentionId, int limit, double minimumSimilarity) {
        if (limit <= 0 || limit > 500) throw new IllegalArgumentException("limit must be within [1,500]");
        if (!Double.isFinite(minimumSimilarity) || minimumSimilarity < -1 || minimumSimilarity > 1) {
            throw new IllegalArgumentException("minimumSimilarity must be within [-1,1]");
        }
        var watermark = jdbc.sql("SELECT pg_current_wal_lsn()::text")
                .query(String.class)
                .single();
        var target = latestEmbedding(targetMentionId);
        if (target == null)
            return new SearchResult(targetMentionId, watermark, limit, 0, 0, "SOURCE_EMBEDDING_MISSING", List.of());
        if (speechProxy(targetMentionId))
            return new SearchResult(targetMentionId, watermark, limit, 0, 0, "SOURCE_SPEECH_PROXY", List.of());
        var targetEndpoint = endpoint(targetMentionId);
        if (targetEndpoint == null)
            return new SearchResult(targetMentionId, watermark, limit, 0, 0, "SOURCE_ASSIGNMENT_MISSING", List.of());
        var pool = jdbc.sql("""
                SELECT DISTINCT ON (embedding.mention_id)
                       embedding.mention_id, embedding.embedding, run.article_id,
                       mention.extraction_run_id, article.published_at,
                       pg_current_wal_lsn()::text AS watermark
                FROM event_mention_embeddings embedding
                JOIN event_mentions mention ON mention.id=embedding.mention_id
                JOIN event_extraction_runs run ON run.id=mention.extraction_run_id
                JOIN articles article ON article.id=run.article_id
                WHERE embedding.mention_id<>:target
                  AND embedding.provider=:provider AND embedding.model=:model
                  AND embedding.model_version=:modelVersion AND embedding.dimensions=:dimensions
                  AND NOT EXISTS (SELECT 1 FROM event_extraction_run_supersessions supersession
                                  WHERE supersession.superseded_run_id=run.id)
                ORDER BY embedding.mention_id, embedding.created_at DESC
                LIMIT :pool
                """)
                .param("target", targetMentionId)
                .param("provider", target.provider())
                .param("model", target.model())
                .param("modelVersion", target.modelVersion())
                .param("dimensions", target.vector().length)
                .param("pool", BOUNDED_POOL)
                .query((row, number) -> new Row(
                        row.getObject("mention_id", UUID.class),
                        row.getObject("extraction_run_id", UUID.class),
                        vector(row.getArray("embedding")),
                        row.getString("watermark")))
                .list();
        var speechProxies = speechProxyIdsForPool(pool);
        var rankedByCanonicalPair = new HashMap<SemanticPair, Scored>();
        for (var row : pool) {
            if (speechProxies.contains(row.mentionId())) continue;
            var score = cosine(target.vector(), row.vector());
            if (score < minimumSimilarity) continue;
            var source = endpoint(row.mentionId());
            if (source != null && !semanticIdentity(source).equals(semanticIdentity(targetEndpoint))) {
                // Similarity nominates related endpoints but cannot establish causal direction.
                // Emit both directed hypotheses so arrival order never becomes semantic evidence.
                nominate(rankedByCanonicalPair, source, targetEndpoint, score, row.watermark());
                nominate(rankedByCanonicalPair, targetEndpoint, source, score, row.watermark());
            }
        }
        var ranked = new ArrayList<>(rankedByCanonicalPair.values());
        ranked.sort(Comparator.comparingDouble(Scored::score)
                .reversed()
                .thenComparing(value -> value.source().endpointId())
                .thenComparing(value -> value.target().endpointId()));
        var result = new ArrayList<Discovery>();
        for (var scored : ranked.stream().limit(limit).toList()) {
            result.add(new Discovery(
                    scored.source(), scored.target(), scored.score(), result.size() + 1, scored.watermark()));
        }
        return new SearchResult(
                targetMentionId, watermark, limit, pool.size() * 2, ranked.size(), "COMPLETED", List.copyOf(result));
    }

    private static void nominate(
            HashMap<SemanticPair, Scored> nominations,
            CausalEndpointReference source,
            CausalEndpointReference target,
            double score,
            String watermark) {
        var key = new SemanticPair(semanticIdentity(source), semanticIdentity(target));
        var candidate = new Scored(source, target, score, watermark);
        nominations.merge(
                key,
                candidate,
                (current, replacement) -> replacement.score() > current.score() ? replacement : current);
    }

    private static UUID semanticIdentity(CausalEndpointReference endpoint) {
        return endpoint.eventId() == null ? endpoint.endpointId() : endpoint.eventId();
    }

    @Override
    public SearchResult impact(UUID changedMentionId, int limit, TypeCompatibility compatibility) {
        if (limit <= 0 || limit > 500) throw new IllegalArgumentException("limit must be within [1,500]");
        Objects.requireNonNull(compatibility, "compatibility must not be null");
        var watermark = jdbc.sql("SELECT pg_current_wal_lsn()::text")
                .query(String.class)
                .single();
        var changed = typedEndpoint(changedMentionId);
        if (changed == null)
            return new SearchResult(changedMentionId, watermark, limit, 0, 0, "SOURCE_ASSIGNMENT_MISSING", List.of());
        if (changed.type() == null)
            return new SearchResult(changedMentionId, watermark, limit, 0, 0, "SOURCE_TYPE_UNMAPPED", List.of());
        if (speechProxy(changedMentionId))
            return new SearchResult(changedMentionId, watermark, limit, 0, 0, "SOURCE_SPEECH_PROXY", List.of());
        var pool = jdbc.sql("""
                SELECT mention.id AS mention_id, mention.extraction_run_id,
                       COALESCE(event.canonical_type, mention.event_type) AS event_type,article.published_at
                FROM event_mentions mention
                JOIN event_extraction_runs run ON run.id=mention.extraction_run_id
                JOIN articles article ON article.id=run.article_id
                LEFT JOIN event_mention_assignment_versions assignment
                  ON assignment.mention_id=mention.id AND assignment.current
                LEFT JOIN events event ON event.id=assignment.event_id
                WHERE mention.id<>:changed
                  AND COALESCE(event.canonical_type, mention.event_type) IS NOT NULL
                  AND NOT EXISTS (SELECT 1 FROM event_extraction_run_supersessions supersession
                                  WHERE supersession.superseded_run_id=run.id)
                ORDER BY article.published_at DESC,mention.id
                LIMIT :pool
                """)
                .param("changed", changedMentionId)
                .param("pool", BOUNDED_POOL)
                .query((row, number) -> new TypedRow(
                        row.getObject("mention_id", UUID.class),
                        row.getObject("extraction_run_id", UUID.class),
                        row.getString("event_type"),
                        row.getObject("published_at", OffsetDateTime.class)))
                .list();
        var speechProxies = speechProxyIdsForRuns(
                pool.stream().map(TypedRow::extractionRunId).toList());
        var ranked = new ArrayList<ImpactScored>();
        for (var row : pool) {
            if (speechProxies.contains(row.mentionId())) continue;
            var other = endpoint(row.mentionId());
            if (other == null || other.endpointId().equals(changed.reference().endpointId())) continue;
            var distance = Math.abs(ChronoUnit.SECONDS.between(row.publishedAt(), changed.publishedAt()));
            addImpact(
                    ranked,
                    other,
                    row.type(),
                    changed.reference(),
                    changed.type(),
                    compatibility.score(row.type(), changed.type()),
                    distance,
                    watermark);
            addImpact(
                    ranked,
                    changed.reference(),
                    changed.type(),
                    other,
                    row.type(),
                    compatibility.score(changed.type(), row.type()),
                    distance,
                    watermark);
        }
        ranked.sort(Comparator.comparingDouble(ImpactScored::score)
                .reversed()
                .thenComparingLong(ImpactScored::distanceSeconds)
                .thenComparing(value -> value.source().endpointId())
                .thenComparing(value -> value.target().endpointId()));
        var result = new ArrayList<Discovery>();
        for (var scored : ranked.stream().limit(limit).toList()) {
            result.add(new Discovery(
                    scored.source(), scored.target(), scored.score(), result.size() + 1, scored.watermark()));
        }
        return new SearchResult(
                changedMentionId, watermark, limit, pool.size() * 2, ranked.size(), "COMPLETED", List.copyOf(result));
    }

    private static void addImpact(
            List<ImpactScored> ranked,
            CausalEndpointReference source,
            String sourceType,
            CausalEndpointReference target,
            String targetType,
            double score,
            long distanceSeconds,
            String watermark) {
        if (!Double.isFinite(score) || score < 0 || score > 1) {
            throw new IllegalArgumentException(
                    "compatibility score must be within [0,1] for " + sourceType + ">" + targetType);
        }
        if (score > 0) ranked.add(new ImpactScored(source, target, score, distanceSeconds, watermark));
    }

    private TypedEndpoint typedEndpoint(UUID mentionId) {
        var reference = endpoint(mentionId);
        if (reference == null) return null;
        return jdbc.sql("""
                SELECT COALESCE(event.canonical_type, mention.event_type) AS event_type,article.published_at
                FROM event_mentions mention
                JOIN event_extraction_runs run ON run.id=mention.extraction_run_id
                JOIN articles article ON article.id=run.article_id
                LEFT JOIN event_mention_assignment_versions assignment
                  ON assignment.mention_id=mention.id AND assignment.current
                LEFT JOIN events event ON event.id=assignment.event_id
                WHERE mention.id=:id
                """)
                .param("id", mentionId)
                .query((row, number) -> new TypedEndpoint(
                        reference, row.getString("event_type"), row.getObject("published_at", OffsetDateTime.class)))
                .optional()
                .orElse(null);
    }

    private Embedding latestEmbedding(UUID mentionId) {
        return jdbc.sql("""
                SELECT provider,model,model_version,embedding FROM event_mention_embeddings
                WHERE mention_id=:id ORDER BY created_at DESC LIMIT 1
                """)
                .param("id", mentionId)
                .query((row, number) -> new Embedding(
                        row.getString("provider"),
                        row.getString("model"),
                        row.getString("model_version"),
                        vector(row.getArray("embedding"))))
                .optional()
                .orElse(null);
    }

    /** A reporting shell is not a semantic causal endpoint when its asserted event is extracted separately. */
    private boolean speechProxy(UUID mentionId) {
        var mentions = jdbc.sql("""
                SELECT id,extraction_run_id,event_type,raw_type_label,statement
                FROM event_mentions
                WHERE extraction_run_id=(SELECT extraction_run_id FROM event_mentions WHERE id=:id)
                """)
                .param("id", mentionId)
                .query((row, number) -> new SpeechMention(
                        row.getObject("id", UUID.class),
                        row.getObject("extraction_run_id", UUID.class),
                        row.getString("event_type"),
                        row.getString("raw_type_label"),
                        row.getString("statement")))
                .list();
        return speechProxyIds(mentions).contains(mentionId);
    }

    private Set<UUID> speechProxyIdsForPool(List<Row> pool) {
        return speechProxyIdsForRuns(pool.stream().map(Row::extractionRunId).toList());
    }

    private Set<UUID> speechProxyIdsForRuns(List<UUID> rawRunIds) {
        var runIds = rawRunIds.stream().distinct().toList();
        if (runIds.isEmpty()) return Set.of();
        var mentions = jdbc.sql("""
                SELECT id,extraction_run_id,event_type,raw_type_label,statement
                FROM event_mentions WHERE extraction_run_id IN (:runs)
                """)
                .param("runs", runIds)
                .query((row, number) -> new SpeechMention(
                        row.getObject("id", UUID.class),
                        row.getObject("extraction_run_id", UUID.class),
                        row.getString("event_type"),
                        row.getString("raw_type_label"),
                        row.getString("statement")))
                .list();
        return speechProxyIds(mentions);
    }

    private static Set<UUID> speechProxyIds(List<SpeechMention> mentions) {
        var byRun = new HashMap<UUID, List<SpeechMention>>();
        mentions.forEach(mention -> byRun.computeIfAbsent(mention.extractionRunId(), ignored -> new ArrayList<>())
                .add(mention));
        var result = new HashSet<UUID>();
        for (var mention : mentions) {
            if (!SpeechActPolicy.isSpeechAct(mention.eventType(), mention.rawTypeLabel())) continue;
            var nested = byRun.getOrDefault(mention.extractionRunId(), List.of()).stream()
                    .filter(content -> !content.id().equals(mention.id()))
                    .filter(content -> !SpeechActPolicy.isSpeechAct(content.eventType(), content.rawTypeLabel()))
                    .anyMatch(content -> SpeechActPolicy.nestedStatement(mention.statement(), content.statement()));
            if (nested) result.add(mention.id());
        }
        return Set.copyOf(result);
    }

    private CausalEndpointReference endpoint(UUID mentionId) {
        return jdbc.sql("""
                SELECT assignment.assignment_version, assignment.state, assignment.event_id,
                       assignment.material_fingerprint
                FROM event_mention_assignment_versions assignment
                WHERE assignment.mention_id=:id AND assignment.current
                """)
                .param("id", mentionId)
                .query((row, number) -> {
                    var eventId = row.getObject("event_id", UUID.class);
                    return new CausalEndpointReference(
                            mentionId,
                            eventId == null ? CausalEndpointReference.Kind.MENTION : CausalEndpointReference.Kind.EVENT,
                            List.of(mentionId),
                            eventId,
                            row.getLong("assignment_version"),
                            row.getString("material_fingerprint").strip());
                })
                .optional()
                .orElse(null);
    }

    private static double[] vector(Array array) {
        try {
            var raw = (Object[]) array.getArray();
            var result = new double[raw.length];
            for (var index = 0; index < raw.length; index++) result[index] = ((Number) raw[index]).doubleValue();
            return result;
        } catch (SQLException failure) {
            throw new IllegalStateException("could not read mention embedding", failure);
        }
    }

    private static double cosine(double[] left, double[] right) {
        if (left.length != right.length || left.length == 0) return -1;
        double dot = 0, leftNorm = 0, rightNorm = 0;
        for (var index = 0; index < left.length; index++) {
            dot += left[index] * right[index];
            leftNorm += left[index] * left[index];
            rightNorm += right[index] * right[index];
        }
        return leftNorm == 0 || rightNorm == 0 ? -1 : dot / Math.sqrt(leftNorm * rightNorm);
    }

    private record Embedding(String provider, String model, String modelVersion, double[] vector) {}

    private record Row(UUID mentionId, UUID extractionRunId, double[] vector, String watermark) {}

    private record TypedRow(UUID mentionId, UUID extractionRunId, String type, OffsetDateTime publishedAt) {}

    private record TypedEndpoint(CausalEndpointReference reference, String type, OffsetDateTime publishedAt) {}

    private record SemanticPair(UUID sourceId, UUID targetId) {}

    private record SpeechMention(
            UUID id, UUID extractionRunId, String eventType, String rawTypeLabel, String statement) {}

    private record Scored(
            CausalEndpointReference source, CausalEndpointReference target, double score, String watermark) {}

    private record ImpactScored(
            CausalEndpointReference source,
            CausalEndpointReference target,
            double score,
            long distanceSeconds,
            String watermark) {}
}
