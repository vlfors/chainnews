package dev.vlfors.chainnews;

import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * REL-127 source-claim matching. Extraction is scored against grounded mention content in the
 * article that made the claim; Event binding is deliberately reported by later stages.
 */
final class CausalBenchmarkPropositionMatcher {
    static final String EXTRACTED_SOURCE_CLAIM = "EXTRACTED_SOURCE_CLAIM";
    static final String CLAIM_ENDPOINT_MISMATCH = "CLAIM_ENDPOINT_MISMATCH";
    static final String MODEL_OMITTED = "MODEL_OMITTED";

    private CausalBenchmarkPropositionMatcher() {}

    static Trace read(JdbcClient db, JsonNode dataset, JsonNode pair, Map<String, UUID> articleIds) {
        var articleKeys =
                List.of(pair.path("cause").asString(), pair.path("effect").asString());
        var articleIdSet = new LinkedHashSet<UUID>();
        articleKeys.stream().map(articleIds::get).filter(Objects::nonNull).forEach(articleIdSet::add);
        if (articleIdSet.isEmpty()) return Trace.missing(MODEL_OMITTED, List.of());

        var causeGold = gold(
                dataset,
                articleKeys,
                articleIds,
                strings(pair.path("causeTypes")),
                strings(pair.path("causeEquivalentStatements")));
        var effectGold = gold(
                dataset,
                articleKeys,
                articleIds,
                strings(pair.path("effectTypes")),
                strings(pair.path("effectEquivalentStatements")));
        if (causeGold.isEmpty() || effectGold.isEmpty()) return Trace.missing(MODEL_OMITTED, List.of());

        var claims = db.sql("""
                SELECT claim.id AS claim_id, run.article_id,
                       cause.id AS cause_mention_id, cause.event_type AS cause_type,
                       cause.raw_type_label AS cause_raw_type, cause.statement AS cause_statement,
                       cause.mention_key AS cause_provenance, cause_assignment.event_id AS cause_event_id,
                       effect.id AS effect_mention_id, effect.event_type AS effect_type,
                       effect.raw_type_label AS effect_raw_type, effect.statement AS effect_statement,
                       effect.mention_key AS effect_provenance, effect_assignment.event_id AS effect_event_id
                FROM event_relation_claims claim
                JOIN event_extraction_runs run ON run.id=claim.extraction_run_id
                JOIN event_mentions cause ON cause.id=claim.cause_mention_id
                JOIN event_mentions effect ON effect.id=claim.effect_mention_id
                LEFT JOIN event_mention_assignments cause_assignment
                  ON cause_assignment.mention_id=cause.id AND cause_assignment.active
                LEFT JOIN event_mention_assignments effect_assignment
                  ON effect_assignment.mention_id=effect.id AND effect_assignment.active
                WHERE claim.contract_version=2
                  AND claim.author_presents_as_explanation
                  AND claim.polarity='SUPPORTS'
                  AND NOT claim.negated
                  AND run.article_id IN (:articles)
                  AND NOT EXISTS (
                    SELECT 1 FROM event_extraction_run_supersessions supersession
                    WHERE supersession.superseded_run_id=claim.extraction_run_id)
                ORDER BY claim.created_at, claim.id
                """)
                .param("articles", articleIdSet)
                .query((row, number) -> new Claim(
                        row.getObject("claim_id", UUID.class), row.getObject("article_id", UUID.class),
                        endpoint(row, "cause"), endpoint(row, "effect")))
                .list();

        for (var claim : claims) {
            if (matches(causeGold, claim.articleId(), claim.cause())
                    && matches(effectGold, claim.articleId(), claim.effect())) {
                return Trace.matched(claim, claims);
            }
        }
        return Trace.missing(claims.isEmpty() ? MODEL_OMITTED : CLAIM_ENDPOINT_MISMATCH, claims);
    }

    private static Endpoint endpoint(ResultSet row, String side) throws SQLException {
        return new Endpoint(
                row.getObject(side + "_mention_id", UUID.class),
                row.getString(side + "_type"),
                row.getString(side + "_raw_type"),
                row.getString(side + "_statement"),
                row.getString(side + "_provenance"),
                row.getObject(side + "_event_id", UUID.class));
    }

    private static boolean matches(List<CausalBenchmarkEndpointMatcher.Gold> gold, UUID articleId, Endpoint endpoint) {
        return gold.stream().anyMatch(expected -> {
            var match = CausalBenchmarkEndpointMatcher.match(
                    expected,
                    new CausalBenchmarkEndpointMatcher.Observed(
                            endpoint.mentionId().toString(),
                            articleId,
                            endpoint.canonicalType(),
                            endpoint.rawTypeLabel(),
                            endpoint.statement(),
                            endpoint.provenance()));
            // A mapped endpoint of the wrong category is a grounded textual neighbour, not the
            // frozen endpoint. Unclassified content remains eligible for the open-type path.
            return match.matched()
                    && (expected.optionalTypes().isEmpty()
                            || endpoint.canonicalType() == null
                            || match.categoryCompatible());
        });
    }

    private static List<CausalBenchmarkEndpointMatcher.Gold> gold(
            JsonNode dataset,
            List<String> articleKeys,
            Map<String, UUID> articleIds,
            Set<String> optionalTypes,
            Set<String> equivalentStatements) {
        var result = new ArrayList<CausalBenchmarkEndpointMatcher.Gold>();
        for (var key : articleKeys) {
            var articleId = articleIds.get(key);
            if (articleId == null) continue;
            var statements = new ArrayList<String>();
            for (var article : dataset.path("articles")) {
                if (!key.equals(article.path("id").asString())) continue;
                if (!equivalentStatements.isEmpty()) {
                    for (var statement : equivalentStatements) {
                        if (article.path("content").asString().contains(statement)) statements.add(statement);
                    }
                } else {
                    for (var mention : article.path("expectedMentions")) {
                        if (optionalTypes.isEmpty()
                                || optionalTypes.contains(mention.path("type").asString())) {
                            statements.add(mention.path("statement").asString());
                        }
                    }
                }
            }
            if (!statements.isEmpty()) {
                result.add(new CausalBenchmarkEndpointMatcher.Gold(articleId, optionalTypes, statements));
            }
        }
        return List.copyOf(result);
    }

    private static Set<String> strings(JsonNode node) {
        var result = new LinkedHashSet<String>();
        node.forEach(value -> result.add(value.asString()));
        return Set.copyOf(result);
    }

    record Endpoint(
            UUID mentionId,
            String canonicalType,
            String rawTypeLabel,
            String statement,
            String provenance,
            UUID eventId) {}

    record Claim(UUID claimId, UUID articleId, Endpoint cause, Endpoint effect) {}

    record RuntimePair(UUID causeEventId, UUID effectEventId) {}

    record Trace(
            boolean extracted,
            String status,
            int positiveClaimsConsidered,
            Claim matchedClaim,
            List<Claim> consideredClaims) {
        Trace {
            consideredClaims = List.copyOf(consideredClaims);
        }

        private static Trace matched(Claim claim, List<Claim> considered) {
            return new Trace(true, EXTRACTED_SOURCE_CLAIM, considered.size(), claim, considered);
        }

        private static Trace missing(String status, List<Claim> considered) {
            return new Trace(false, status, considered.size(), null, considered);
        }

        Optional<RuntimePair> runtimePair() {
            if (matchedClaim == null
                    || matchedClaim.cause().eventId() == null
                    || matchedClaim.effect().eventId() == null
                    || matchedClaim
                            .cause()
                            .eventId()
                            .equals(matchedClaim.effect().eventId())) {
                return Optional.empty();
            }
            return Optional.of(new RuntimePair(
                    matchedClaim.cause().eventId(), matchedClaim.effect().eventId()));
        }

        Map<String, Object> report() {
            var result = new LinkedHashMap<String, Object>();
            result.put("status", status);
            result.put("positiveClaimsConsidered", positiveClaimsConsidered);
            if (matchedClaim != null) {
                result.put("claimId", matchedClaim.claimId().toString());
                result.put("articleId", matchedClaim.articleId().toString());
                result.put("cause", endpointReport(matchedClaim.cause()));
                result.put("effect", endpointReport(matchedClaim.effect()));
            } else if (!consideredClaims.isEmpty()) {
                result.put(
                        "observedClaims",
                        consideredClaims.stream()
                                .limit(20)
                                .map(Trace::claimReport)
                                .toList());
            }
            return Map.copyOf(result);
        }

        private static Map<String, Object> claimReport(Claim claim) {
            return Map.of(
                    "claimId",
                    claim.claimId().toString(),
                    "articleId",
                    claim.articleId().toString(),
                    "cause",
                    endpointReport(claim.cause()),
                    "effect",
                    endpointReport(claim.effect()));
        }

        private static Map<String, Object> endpointReport(Endpoint endpoint) {
            var result = new LinkedHashMap<String, Object>();
            result.put("mentionId", endpoint.mentionId().toString());
            result.put("rawTypeLabel", endpoint.rawTypeLabel());
            result.put("canonicalType", endpoint.canonicalType());
            result.put(
                    "eventId",
                    endpoint.eventId() == null ? null : endpoint.eventId().toString());
            result.put("statement", endpoint.statement());
            result.put("provenance", endpoint.provenance());
            return Collections.unmodifiableMap(result);
        }
    }
}
