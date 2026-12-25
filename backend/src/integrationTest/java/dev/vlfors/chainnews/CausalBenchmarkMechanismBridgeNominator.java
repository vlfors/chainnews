package dev.vlfors.chainnews;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.text.Normalizer;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Run-final, read-only nomination of possible adjacent mechanism legs from canonical facts that did not already
 * produce a claim or candidate-selection edge. A nomination is retrieval only: every returned leg remains
 * DISCOVERY evidence and must be independently reviewed before it can complete a mediated path.
 */
final class CausalBenchmarkMechanismBridgeNominator {
    private static final int MAXIMUM_NOMINATIONS_PER_SOURCE = 6;
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Set<String> STOP_WORDS = Set.of(
            "about", "after", "again", "against", "among", "because", "before", "being", "below", "between", "could",
            "during", "first", "from", "into", "more", "most", "other", "over", "same", "than", "that", "their",
            "there", "these", "they", "this", "through", "under", "very", "were", "what", "when", "where", "which",
            "while", "with", "would");

    private final Map<UUID, EventNode> nodes;

    private CausalBenchmarkMechanismBridgeNominator(Collection<EventNode> nodes) {
        var indexed = new TreeMap<UUID, EventNode>();
        nodes.forEach(node -> indexed.put(node.eventId(), node));
        this.nodes = Map.copyOf(indexed);
    }

    static CausalBenchmarkMechanismBridgeNominator empty() {
        return new CausalBenchmarkMechanismBridgeNominator(List.of());
    }

    static CausalBenchmarkMechanismBridgeNominator fromNodes(Collection<EventNode> nodes) {
        return new CausalBenchmarkMechanismBridgeNominator(nodes);
    }

    static CausalBenchmarkMechanismBridgeNominator load(JdbcClient db) {
        Objects.requireNonNull(db);
        var builders = new TreeMap<UUID, NodeBuilder>();
        db.sql("""
                SELECT event_id, time_start, time_end_exclusive
                FROM candidate_event_facts
                WHERE consistency_status = 'CONSISTENT'
                  AND identity_status IN ('CONFIRMED', 'PROVISIONAL')
                ORDER BY event_id
                """)
                .query((row, number) -> {
                    var id = row.getObject("event_id", UUID.class);
                    var builder = builders.computeIfAbsent(id, NodeBuilder::new);
                    builder.timeStart = instant(row.getObject("time_start", OffsetDateTime.class));
                    builder.timeEndExclusive = instant(row.getObject("time_end_exclusive", OffsetDateTime.class));
                    return id;
                })
                .list();
        if (builders.isEmpty()) return empty();

        db.sql("""
                SELECT assignment.event_id, run.article_id, article.published_at,
                       mention.statement, article.title, article.content
                FROM event_mention_assignment_versions assignment
                JOIN event_mentions mention ON mention.id = assignment.mention_id
                JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                JOIN articles article ON article.id = run.article_id
                WHERE assignment.current AND assignment.state = 'ASSIGNED'
                  AND assignment.event_id IN (:ids)
                ORDER BY assignment.event_id, article.published_at, run.article_id, mention.mention_index
                """)
                .param("ids", builders.keySet())
                .query((row, number) -> {
                    var builder = builders.get(row.getObject("event_id", UUID.class));
                    if (builder == null) return 0;
                    builder.articleIds.add(row.getObject("article_id", UUID.class));
                    var publishedAt = instant(row.getObject("published_at", OffsetDateTime.class));
                    if (publishedAt != null
                            && (builder.earliestPublication == null
                                    || publishedAt.isBefore(builder.earliestPublication))) {
                        builder.earliestPublication = publishedAt;
                    }
                    builder.tokens.addAll(tokens(row.getString("statement")));
                    builder.tokens.addAll(tokens(row.getString("title")));
                    builder.tokens.addAll(tokens(row.getString("content")));
                    return 0;
                })
                .list();

        db.sql("""
                SELECT event_id, entity_id, entity_role
                FROM candidate_event_entities
                WHERE event_id IN (:ids)
                ORDER BY event_id, entity_id, entity_role
                """)
                .param("ids", builders.keySet())
                .query((row, number) -> {
                    var builder = builders.get(row.getObject("event_id", UUID.class));
                    if (builder == null) return 0;
                    var entityId = row.getObject("entity_id", UUID.class);
                    if ("LOCATION".equals(row.getString("entity_role"))) builder.locationIds.add(entityId);
                    else builder.entityIds.add(entityId);
                    return 0;
                })
                .list();
        return fromNodes(builders.values().stream().map(NodeBuilder::build).toList());
    }

    List<Nomination> nominate(Collection<UUID> causeEndpoints, Collection<UUID> effectEndpoints) {
        var nominations = new TreeMap<String, Nomination>();
        for (var causeId : causeEndpoints) {
            for (var effectId : effectEndpoints) {
                if (causeId.equals(effectId)) continue;
                nominate(causeId, effectId)
                        .forEach(candidate -> nominations.merge(candidate.key(), candidate, Nomination::stronger));
            }
        }
        return List.copyOf(nominations.values());
    }

    private List<Nomination> nominate(UUID causeId, UUID effectId) {
        var cause = nodes.get(causeId);
        var effect = nodes.get(effectId);
        if (cause == null
                || effect == null
                || cause.orderTime() == null
                || effect.orderTime() == null
                || !cause.orderTime().isBefore(effect.orderTime())) return List.of();

        var window = nodes.values().stream()
                .filter(node -> node.orderTime() != null)
                .filter(node -> !node.orderTime().isBefore(cause.orderTime())
                        && !node.orderTime().isAfter(effect.orderTime()))
                .sorted(EventNode.ORDER)
                .toList();
        if (window.size() < 3) return List.of();

        var result = new ArrayList<Nomination>();
        for (int sourceIndex = 0; sourceIndex < window.size() - 1; sourceIndex++) {
            var source = window.get(sourceIndex);
            var candidates = new ArrayList<Nomination>();
            for (int targetIndex = sourceIndex + 1; targetIndex < window.size(); targetIndex++) {
                var target = window.get(targetIndex);
                if (source.eventId().equals(causeId) && target.eventId().equals(effectId)) continue;
                var nomination = nomination(source, target, targetIndex == sourceIndex + 1);
                if (nomination != null) candidates.add(nomination);
            }
            candidates.stream()
                    .sorted(Nomination.ORDER)
                    .limit(MAXIMUM_NOMINATIONS_PER_SOURCE)
                    .forEach(result::add);
        }
        return result;
    }

    private static Nomination nomination(EventNode source, EventNode target, boolean adjacent) {
        var sharedArticles = intersectionSize(source.articleIds(), target.articleIds());
        var sharedEntities = intersectionSize(source.entityIds(), target.entityIds());
        var sharedLocations = intersectionSize(source.locationIds(), target.locationIds());
        var sharedTokens = intersectionSize(source.tokens(), target.tokens());
        var signals = new LinkedHashSet<String>();
        if (sharedArticles > 0) signals.add("SAME_ARTICLE_CONTEXT");
        if (sharedEntities > 0) signals.add("SHARED_CARRIER_ENTITY");
        if (sharedTokens >= 2) signals.add("REPEATED_FACT_TERMS");
        if (sharedLocations > 0 && sharedTokens > 0) signals.add("LOCATION_AND_FACT_CONTINUITY");
        if (adjacent && sharedTokens > 0) signals.add("TEMPORAL_ADJACENCY_WITH_FACT_CONTINUITY");
        if (signals.isEmpty()) return null;

        var strength = sharedArticles * 8
                + sharedEntities * 6
                + Math.min(sharedTokens, 6) * 3
                + sharedLocations * 2
                + (adjacent ? 1 : 0);
        var rank = Math.max(300, 500 - strength);
        return new Nomination(source.eventId(), target.eventId(), rank, List.copyOf(signals));
    }

    private static int intersectionSize(Set<?> left, Set<?> right) {
        if (left.size() > right.size()) return intersectionSize(right, left);
        var count = 0;
        for (var value : left) if (right.contains(value)) count++;
        return count;
    }

    private static Set<String> tokens(String value) {
        if (value == null || value.isBlank()) return Set.of();
        var normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        var result = new HashSet<String>();
        for (var token : TOKEN_SPLIT.split(normalized)) {
            if (token.length() >= 4 && !STOP_WORDS.contains(token)) result.add(token);
        }
        return result;
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    record EventNode(
            UUID eventId,
            Instant timeStart,
            Instant timeEndExclusive,
            Instant earliestPublication,
            Set<UUID> articleIds,
            Set<UUID> entityIds,
            Set<UUID> locationIds,
            Set<String> tokens) {
        private static final Comparator<EventNode> ORDER =
                Comparator.comparing(EventNode::orderTime).thenComparing(EventNode::eventId);

        EventNode {
            Objects.requireNonNull(eventId);
            articleIds = Set.copyOf(articleIds);
            entityIds = Set.copyOf(entityIds);
            locationIds = Set.copyOf(locationIds);
            tokens = tokens.stream()
                    .map(value -> value.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toUnmodifiableSet());
        }

        Instant orderTime() {
            return timeStart == null ? earliestPublication : timeStart;
        }
    }

    record Nomination(UUID source, UUID target, int rank, List<String> signals) {
        private static final Comparator<Nomination> ORDER = Comparator.comparingInt(Nomination::rank)
                .thenComparing(Nomination::source)
                .thenComparing(Nomination::target);

        Nomination {
            Objects.requireNonNull(source);
            Objects.requireNonNull(target);
            signals = List.copyOf(signals);
        }

        String key() {
            return source + ">" + target;
        }

        String referenceId() {
            return "canonical-bridge:" + source + ":" + target;
        }

        String evidenceKind() {
            return "BOUNDED_CANONICAL_BRIDGE:" + String.join("+", signals);
        }

        private static Nomination stronger(Nomination left, Nomination right) {
            return ORDER.compare(left, right) <= 0 ? left : right;
        }
    }

    private static final class NodeBuilder {
        private final UUID eventId;
        private Instant timeStart;
        private Instant timeEndExclusive;
        private Instant earliestPublication;
        private final Set<UUID> articleIds = new LinkedHashSet<>();
        private final Set<UUID> entityIds = new LinkedHashSet<>();
        private final Set<UUID> locationIds = new LinkedHashSet<>();
        private final Set<String> tokens = new LinkedHashSet<>();

        private NodeBuilder(UUID eventId) {
            this.eventId = eventId;
        }

        private EventNode build() {
            return new EventNode(
                    eventId,
                    timeStart,
                    timeEndExclusive,
                    earliestPublication,
                    articleIds,
                    entityIds,
                    locationIds,
                    tokens);
        }
    }
}
