package dev.vlfors.chainnews;

import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Source-grounded gold endpoint equivalence for benchmark scoring.
 *
 * <p>A matched mention and its active canonical Event are aliases only for scoring the same grounded endpoint.
 * Role-specific statements prevent a shared broad type (for example MARKET_MOVEMENT) from making unrelated
 * mentions equivalent. Explicit incidental relations are reported separately and never become gold pairs.</p>
 */
final class CausalBenchmarkGoldEquivalence {
    private static final Set<String> SOURCE_CLAIM_LABELS = Set.of("CAUSAL", "REPORTED", "SUPPORTED");

    private final JdbcClient db;
    private final JsonNode dataset;
    private final Map<String, UUID> articleIds;
    private final Map<String, JsonNode> articles;

    CausalBenchmarkGoldEquivalence(JdbcClient db, JsonNode dataset, Map<String, UUID> articleIds) {
        this.db = db;
        this.dataset = dataset;
        this.articleIds = articleIds;
        this.articles = new HashMap<>();
        dataset.path("articles")
                .forEach(article -> articles.put(article.path("id").asString(), article));
    }

    boolean hasActiveCanonicalProposition(JsonNode pair) {
        var causes = canonicalEvents(sideAliases(pair, "cause"));
        var effects = canonicalEvents(sideAliases(pair, "effect"));
        if (causes.isEmpty() || effects.isEmpty()) return false;
        return db.sql("""
                SELECT count(*) FROM event_relation_proposition_links
                WHERE status = 'ACTIVE' AND cause_event_id IN (:causes) AND effect_event_id IN (:effects)
                """)
                        .param("causes", causes)
                        .param("effects", effects)
                        .query(Long.class)
                        .single()
                > 0;
    }

    /** Final binding is counted only when it is visible for the pair that actually reached review. */
    boolean isActiveCanonicalProposition(Object sourceEventId, Object targetEventId) {
        if (sourceEventId == null || targetEventId == null) return false;
        final UUID source;
        final UUID target;
        try {
            source = UUID.fromString(String.valueOf(sourceEventId));
            target = UUID.fromString(String.valueOf(targetEventId));
        } catch (IllegalArgumentException invalidEndpoint) {
            return false;
        }
        return db.sql("""
                SELECT count(*) FROM event_relation_proposition_links
                WHERE status='ACTIVE' AND cause_event_id=:source AND effect_event_id=:target
                """)
                        .param("source", source)
                        .param("target", target)
                        .query(Long.class)
                        .single()
                > 0;
    }

    AcceptedAudit classifyAccepted(List<Map<String, Object>> accepted) {
        var gold = goldRelationKeys();
        var incidental = incidentalRelationKeys();
        var frozenExpectations = frozenExpectations();
        var unexpectedRows = new ArrayList<Map<String, Object>>();
        var incidentalRows = new ArrayList<Map<String, Object>>();
        for (var row : accepted) {
            var key = row.get("source") + ">" + row.get("target");
            if (gold.contains(key)) continue;
            var allowance = incidental.get(key);
            if (allowance == null) {
                var reported = new LinkedHashMap<>(row);
                var expectation = frozenExpectations.get(key);
                if (expectation != null) {
                    reported.put("frozenPairId", expectation.pairId());
                    reported.put("frozenExpectedDecision", expectation.decision());
                }
                unexpectedRows.add(Collections.unmodifiableMap(reported));
                continue;
            }
            var reported = new LinkedHashMap<>(row);
            reported.put("incidentalRelation", allowance.id());
            reported.put("incidentalReason", allowance.reason());
            incidentalRows.add(Collections.unmodifiableMap(reported));
        }
        return new AcceptedAudit(List.copyOf(unexpectedRows), List.copyOf(incidentalRows));
    }

    Map<String, Object> selectedPairPreflight(Set<String> selectedPairKeys) {
        var expected = new ArrayList<CausalBenchmarkSelectedPairPreflight.ExpectedPair>();
        for (var pair : dataset.path("pairs")) {
            var aliases = new LinkedHashSet<String>();
            addCrossProduct(aliases, sideAliases(pair, "cause"), sideAliases(pair, "effect"));
            var selectionExpectation = "HARD_NEGATIVE"
                            .equals(pair.path("inferenceMode").asString())
                    ? CausalBenchmarkSelectedPairPreflight.SelectionExpectation.OPTIONAL
                    : "NOT_ACCEPT".equals(pair.path("expectedDecision").asString())
                            ? CausalBenchmarkSelectedPairPreflight.SelectionExpectation.FORBIDDEN
                            : ("CANDIDATE".equals(pair.path("minimumStage").asString())
                                            || "REVIEW"
                                                    .equals(pair.path("minimumStage")
                                                            .asString()))
                                    ? CausalBenchmarkSelectedPairPreflight.SelectionExpectation.REQUIRED
                                    : CausalBenchmarkSelectedPairPreflight.SelectionExpectation.OPTIONAL;
            expected.add(new CausalBenchmarkSelectedPairPreflight.ExpectedPair(
                    pair.path("id").asString(),
                    pair.path("expectedDecision").asString(),
                    pair.path("minimumStage").asString(),
                    aliases,
                    selectionExpectation));
        }
        var successPercent = dataset.path("diagnosticProfile")
                .path("minimumSelectedPairPreflightPercent")
                .asInt(CausalBenchmarkSelectedPairPreflight.DEFAULT_SUCCESS_PERCENT);
        return CausalBenchmarkSelectedPairPreflight.evaluate(
                expected, selectedPairKeys, incidentalRelationKeys().keySet(), successPercent);
    }

    /**
     * Runtime endpoints keep the endpoint from its designated article separate from cross-article restatements.
     * Both sets remain available for scoring, but the primary set may break a preflight tie without discarding
     * the grounded alternatives.
     */
    RuntimeSideEndpoints runtimeSideEndpoints(JsonNode pair, String side) {
        var primaryArticle = pair.path(side).asString();
        var primary = runtimeEndpointIds(sideAliases(pair, side, List.of(primaryArticle)));
        var all = runtimeEndpointIds(sideAliases(
                pair,
                side,
                List.of(pair.path("cause").asString(), pair.path("effect").asString())));
        return new RuntimeSideEndpoints(primary, all);
    }

    /** Runtime endpoints include grounded restatements from either article, normalized to Event when assigned. */
    List<String> runtimeSideEndpointIds(JsonNode pair, String side) {
        return runtimeSideEndpoints(pair, side).allEndpointIds();
    }

    private List<String> runtimeEndpointIds(Set<String> aliases) {
        var result = new LinkedHashSet<String>();
        for (var alias : aliases) {
            if (!alias.startsWith("mention:")) {
                result.add(alias);
                continue;
            }
            var mentionId = UUID.fromString(alias.substring("mention:".length()));
            var assigned =
                    db.sql("""
                    SELECT event_id::text FROM event_mention_assignments
                    WHERE mention_id=:mention AND active
                    """).param("mention", mentionId).query(String.class).optional();
            result.add(assigned.orElse(alias));
        }
        return List.copyOf(result);
    }

    private Set<String> goldRelationKeys() {
        var result = new LinkedHashSet<String>();
        for (var pair : dataset.path("pairs")) {
            if (!SOURCE_CLAIM_LABELS.contains(pair.path("label").asString())) continue;
            addCrossProduct(result, sideAliases(pair, "cause"), sideAliases(pair, "effect"));
        }
        return Set.copyOf(result);
    }

    private Map<String, FrozenExpectation> frozenExpectations() {
        var result = new LinkedHashMap<String, FrozenExpectation>();
        for (var pair : dataset.path("pairs")) {
            var expectation = new FrozenExpectation(
                    pair.path("id").asString(), pair.path("expectedDecision").asString());
            var keys = new LinkedHashSet<String>();
            addCrossProduct(keys, sideAliases(pair, "cause"), sideAliases(pair, "effect"));
            keys.forEach(key -> result.putIfAbsent(key, expectation));
        }
        return Map.copyOf(result);
    }

    private Map<String, IncidentalAllowance> incidentalRelationKeys() {
        var result = new LinkedHashMap<String, IncidentalAllowance>();
        for (var relation : dataset.path("incidentalRelations")) {
            var articleKey = relation.path("article").asString();
            var articleId = articleIds.get(articleKey);
            if (articleId == null) continue;
            var causes = matchingAliases(articleId, strings(relation.path("causeStatements")), Set.of());
            var effects = matchingAliases(articleId, strings(relation.path("effectStatements")), Set.of());
            var allowance = new IncidentalAllowance(
                    relation.path("id").asString(), relation.path("reason").asString());
            for (var cause : causes)
                for (var effect : effects) {
                    if (!sameEndpoint(cause, effect)) result.putIfAbsent(cause + ">" + effect, allowance);
                }
        }
        return Map.copyOf(result);
    }

    private Set<String> sideAliases(JsonNode pair, String side) {
        return sideAliases(
                pair,
                side,
                List.of(pair.path("cause").asString(), pair.path("effect").asString()));
    }

    private Set<String> sideAliases(JsonNode pair, String side, List<String> articleKeys) {
        var equivalentStatements = strings(pair.path(side + "EquivalentStatements"));
        var optionalTypes = strings(pair.path(side + "Types"));
        var result = new LinkedHashSet<String>();
        for (var articleKey : articleKeys) {
            var articleId = articleIds.get(articleKey);
            var article = articles.get(articleKey);
            if (articleId == null || article == null) continue;
            var statements = equivalentStatements.stream()
                    .filter(statement -> article.path("content").asString().contains(statement))
                    .toList();
            if (statements.isEmpty() && equivalentStatements.isEmpty()) {
                var inferred = new ArrayList<String>();
                for (var mention : article.path("expectedMentions")) {
                    if (optionalTypes.isEmpty()
                            || optionalTypes.contains(mention.path("type").asString())) {
                        inferred.add(mention.path("statement").asString());
                    }
                }
                statements = List.copyOf(inferred);
            }
            if (!statements.isEmpty()) {
                result.addAll(matchingAliases(articleId, statements, Set.copyOf(optionalTypes)));
            }
        }
        return Set.copyOf(result);
    }

    private Set<String> matchingAliases(UUID articleId, List<String> statements, Set<String> optionalTypes) {
        var gold = new CausalBenchmarkEndpointMatcher.Gold(articleId, optionalTypes, statements);
        var matched = new ArrayList<Alias>();
        db.sql("""
                SELECT mention.id::text AS mention_id, assignment.event_id::text AS event_id,
                       COALESCE(event.canonical_type, mention.event_type) AS canonical_type,
                       mention.raw_type_label, mention.statement, mention.mention_key
                FROM event_extraction_runs run
                JOIN event_mentions mention ON mention.extraction_run_id=run.id
                LEFT JOIN event_mention_assignments assignment
                  ON assignment.mention_id=mention.id AND assignment.active
                LEFT JOIN events event ON event.id=assignment.event_id
                WHERE run.article_id=:article
                  AND NOT EXISTS (
                    SELECT 1 FROM event_extraction_run_supersessions supersession
                    WHERE supersession.superseded_run_id=run.id)
                ORDER BY run.created_at, mention.mention_index
                """)
                .param("article", articleId)
                .query((row, number) -> {
                    var observed = new CausalBenchmarkEndpointMatcher.Observed(
                            "mention:" + row.getString("mention_id"),
                            articleId,
                            row.getString("canonical_type"),
                            row.getString("raw_type_label"),
                            row.getString("statement"),
                            row.getString("mention_key"));
                    var match = CausalBenchmarkEndpointMatcher.match(gold, observed);
                    if (match.matched())
                        matched.add(new Alias(
                                observed.endpointId(), row.getString("event_id"), match.categoryCompatible()));
                    return 0;
                })
                .list();
        var preferCategory = matched.stream().anyMatch(Alias::categoryCompatible);
        var result = new LinkedHashSet<String>();
        matched.stream()
                .filter(alias -> !preferCategory || alias.categoryCompatible())
                .forEach(alias -> {
                    result.add(alias.mentionId());
                    if (alias.eventId() != null) result.add(alias.eventId());
                });
        return Set.copyOf(result);
    }

    private static List<UUID> canonicalEvents(Set<String> aliases) {
        return aliases.stream()
                .filter(alias -> !alias.startsWith("mention:"))
                .map(UUID::fromString)
                .distinct()
                .toList();
    }

    private static void addCrossProduct(Set<String> result, Set<String> causes, Set<String> effects) {
        for (var cause : causes)
            for (var effect : effects) {
                if (!sameEndpoint(cause, effect)) result.add(cause + ">" + effect);
            }
    }

    private static boolean sameEndpoint(String left, String right) {
        return endpointId(left).equals(endpointId(right));
    }

    private static String endpointId(String value) {
        return value.startsWith("mention:") ? value.substring("mention:".length()) : value;
    }

    private static List<String> strings(JsonNode node) {
        var result = new ArrayList<String>();
        node.forEach(value -> result.add(value.asString()));
        return List.copyOf(result);
    }

    record AcceptedAudit(List<Map<String, Object>> unexpected, List<Map<String, Object>> incidental) {}

    record RuntimeSideEndpoints(List<String> primaryEndpointIds, List<String> allEndpointIds) {}

    private record Alias(String mentionId, String eventId, boolean categoryCompatible) {}

    private record IncidentalAllowance(String id, String reason) {}

    private record FrozenExpectation(String pairId, String decision) {}
}
