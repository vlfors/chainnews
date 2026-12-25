package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.BenchmarkCost;
import org.neo4j.driver.Driver;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/** Pair rows and backlog in the shape {@link CausalBenchmarkV2Score} already scores for a live run. */
final class CausalBenchmarkScriptedReport {
    private final JdbcClient db;
    private final Driver neo4j;

    CausalBenchmarkScriptedReport(JdbcClient db, Driver neo4j) {
        this.db = db;
        this.neo4j = neo4j;
    }

    Map<String, Object> backlog() {
        var row = new LinkedHashMap<String, Object>();
        var activity = BenchmarkActivity.read(db);
        row.put("activityContract", activity.contractVersion());
        row.put("activityStages", activity.stages());
        row.put("activityRunnable", activity.runnable());
        row.put("activityLeasedOrDelayed", activity.leased());
        row.put("activityProgress", activity.progress());
        row.put("dirtyTargets", count("""
                SELECT count(*) FROM candidate_target_state
                WHERE dirty_revision > processed_revision
                """));
        row.put("dirtyTargetDetails", db.sql("""
                SELECT target_event_id::text || ' dirty=' || dirty_revision || ' processed=' || processed_revision
                    || ' claimed=' || coalesce(claimed_revision::text, '-')
                    || ' dirtyNotBefore=' || dirty_not_before::text
                    || ' nextAttempt=' || next_attempt_at::text
                    || ' error=' || coalesce(last_error_code, '-')
                FROM candidate_target_state
                WHERE dirty_revision > processed_revision OR last_error_code IS NOT NULL
                ORDER BY updated_at
                """).query(String.class).list());
        row.put("outboxBacklog", db.sql("""
                SELECT status || ':' || event_type || ':due=' ||
                       CASE WHEN CASE WHEN status='IN_PROGRESS' THEN locked_until ELSE available_at END
                                      <= CURRENT_TIMESTAMP THEN 'true' ELSE 'false' END ||
                       ':count=' || count(*)
                FROM outbox_events
                WHERE status IN ('PENDING','IN_PROGRESS','DEAD')
                GROUP BY status, event_type,
                         CASE WHEN CASE WHEN status='IN_PROGRESS' THEN locked_until ELSE available_at END
                                      <= CURRENT_TIMESTAMP THEN 'true' ELSE 'false' END
                ORDER BY 1
                """).query(String.class).list());
        row.put("openHydrationWork", states("causal_open_candidate_intake", "processing_state", "last_error_code"));
        row.put("openHypothesisWork", states("causal_open_hypothesis_work", "status", "last_error_code"));
        row.put("openReviewWork", states("causal_open_model_review_work", "status", "last_error_code"));
        return row;
    }

    private List<String> states(String table, String state, String error) {
        return db.sql("SELECT " + state + " || ':' || coalesce(" + error + ", '-') || ':' || count(*) FROM " + table
                        + " GROUP BY " + state + ", " + error + " ORDER BY 1")
                .query(String.class)
                .list();
    }

    long anonymousTechnicalBlocks() {
        return count("""
                SELECT count(*) FROM causal_model_reviews
                WHERE outcome = 'TECHNICAL_BLOCKED'
                  AND (hard_block_codes IS NULL OR hard_block_codes = '[]'::jsonb
                       OR hard_block_codes::text LIKE '%ADJUDICATOR_CAUSALITYCONTRACTEXCEPTION%')
                """);
    }

    long activeRelations() {
        return count("SELECT count(*) FROM event_relations");
    }

    long duplicateFreshReviewKeys() {
        return count("""
                SELECT count(*) FROM (
                    SELECT hypothesis_id, model_tier, review_key
                    FROM causal_model_review_keys
                    WHERE reused_from_review_id IS NULL
                    GROUP BY hypothesis_id, model_tier, review_key
                    HAVING count(*) > 1
                ) duplicate
                """);
    }

    Map<String, Object> costLedger(List<UUID> articles) {
        var entries = new ArrayList<BenchmarkCost.Usage>();
        if (!articles.isEmpty()) {
            db.sql("""
                    SELECT id::text AS id, input_tokens, output_tokens, cached_input_tokens
                    FROM event_extraction_runs WHERE article_id IN (:articles)
                    """)
                    .param("articles", articles)
                    .query((row, number) ->
                            entries.add(nonBillableUsage(row, "scripted-extractor", "extraction", true)))
                    .list();
            db.sql("""
                    SELECT embedding.id::text AS id, embedding.input_tokens
                    FROM event_mention_embeddings embedding
                    JOIN event_mentions mention ON mention.id = embedding.mention_id
                    JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                    WHERE run.article_id IN (:articles)
                    """)
                    .param("articles", articles)
                    .query((row, number) -> entries.add(BenchmarkCost.Usage.nonBillable(
                            row.getString("id"),
                            priceKey("scripted", "embedding-v1"),
                            "embedding",
                            longOrNull(row, "input_tokens"),
                            null,
                            null,
                            false)))
                    .list();
            db.sql("""
                    SELECT DISTINCT attempt.attempt_id::text AS id, attempt.input_tokens, attempt.output_tokens,
                                    attempt.cached_input_tokens
                    FROM causal_analysis_attempts attempt
                    JOIN causal_analysis_results result ON result.batch_id = attempt.batch_id
                    JOIN event_mention_assignments assignment ON assignment.active
                      AND assignment.event_id IN (result.source_event_id, result.target_event_id)
                    JOIN event_mentions mention ON mention.id = assignment.mention_id
                    JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                    WHERE run.article_id IN (:articles)
                    """)
                    .param("articles", articles)
                    .query((row, number) -> entries.add(nonBillableUsage(row, "scripted-luna", "luna", true)))
                    .list();
            db.sql("""
                    SELECT DISTINCT call.call_id::text AS id, lower(call.model_tier) AS stage,
                                    call.input_tokens, call.output_tokens, call.cached_input_tokens
                    FROM causal_model_review_calls call
                    JOIN relation_hypotheses hypothesis ON hypothesis.hypothesis_id = call.hypothesis_id
                    JOIN event_mention_assignments assignment ON assignment.active
                      AND assignment.event_id IN (hypothesis.source_event_id, hypothesis.target_event_id)
                    JOIN event_mentions mention ON mention.id = assignment.mention_id
                    JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                    WHERE run.article_id IN (:articles)
                    """)
                    .param("articles", articles)
                    .query((row, number) -> entries.add(
                            nonBillableUsage(row, "scripted-" + row.getString("stage"), row.getString("stage"), true)))
                    .list();
            db.sql("""
                    SELECT DISTINCT review_key.review_id::text AS id, lower(review_key.model_tier) AS stage
                    FROM causal_model_review_keys review_key
                    JOIN relation_hypotheses hypothesis ON hypothesis.hypothesis_id = review_key.hypothesis_id
                    JOIN event_mention_assignments assignment ON assignment.active
                      AND assignment.event_id IN (hypothesis.source_event_id, hypothesis.target_event_id)
                    JOIN event_mentions mention ON mention.id = assignment.mention_id
                    JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                    WHERE run.article_id IN (:articles) AND review_key.reused_from_review_id IS NOT NULL
                    """)
                    .param("articles", articles)
                    .query((row, number) -> entries.add(new BenchmarkCost.Usage(
                            row.getString("id"),
                            priceKey("scripted", row.getString("stage") + "-v1"),
                            row.getString("stage"),
                            null,
                            null,
                            null,
                            true)))
                    .list();
            db.sql("""
                    SELECT DISTINCT assessment.analysis_id::text AS id,
                           (assessment.provider_call->>'inputTokens')::bigint AS input_tokens,
                           (assessment.provider_call->>'outputTokens')::bigint AS output_tokens,
                           (assessment.provider_call->>'cachedInputTokens')::bigint AS cached_input_tokens
                    FROM causal_open_hypothesis_assessments assessment
                    JOIN causal_open_hypothesis_claims lineage
                      ON lineage.hypothesis_id=assessment.hypothesis_id
                    JOIN event_relation_claims claim ON claim.id=lineage.claim_id
                    JOIN event_extraction_runs run ON run.id=claim.extraction_run_id
                    WHERE run.article_id IN (:articles)
                    """)
                    .param("articles", articles)
                    .query((row, number) -> entries.add(nonBillableUsage(row, "scripted-luna", "open-luna", true)))
                    .list();
            db.sql("""
                    SELECT DISTINCT review.review_id::text AS id, lower(review.tier) AS stage,
                           review.input_tokens, review.output_tokens, review.cached_input_tokens
                    FROM causal_open_model_reviews review
                    JOIN causal_open_hypothesis_assessments assessment ON assessment.analysis_id=review.analysis_id
                    JOIN causal_open_hypothesis_claims lineage
                      ON lineage.hypothesis_id=assessment.hypothesis_id
                    JOIN event_relation_claims claim ON claim.id=lineage.claim_id
                    JOIN event_extraction_runs run ON run.id=claim.extraction_run_id
                    WHERE run.article_id IN (:articles)
                    """)
                    .param("articles", articles)
                    .query((row, number) -> entries.add(nonBillableUsage(
                            row, "scripted-" + row.getString("stage"), "open-" + row.getString("stage"), true)))
                    .list();
        }
        var report = BenchmarkCost.estimate(entries, Map.of(), "offline-scripted-v1", null);
        var row = new LinkedHashMap<String, Object>();
        row.put("costStatus", report.costStatus());
        row.put("pricingVersion", report.pricingVersion());
        row.put("estimatedUsd", report.estimatedUsd());
        row.put("estimatedUsdByStage", report.estimatedUsdByStage());
        row.put("attemptsByStage", report.attemptsByStage());
        row.put("attemptsByOutcome", report.attemptsByOutcome());
        row.put("missingUsage", report.missingUsage());
        row.put("missingPrices", report.missingPrices());
        row.put("persistedEntries", entries.size());
        row.put("freshEntries", report.freshEntries());
        row.put("reusedEntries", report.reusedEntries());
        row.put("externalProviderAttemptEvents", count("SELECT count(*) FROM causal_provider_route_attempt_events"));
        row.put(
                "entryIds",
                entries.stream().map(BenchmarkCost.Usage::callId).sorted().toList());
        return row;
    }

    private static BenchmarkCost.Usage nonBillableUsage(
            ResultSet row, String route, String stage, boolean outputMetered) throws SQLException {
        return BenchmarkCost.Usage.nonBillable(
                row.getString("id"),
                priceKey("scripted", route),
                stage,
                longOrNull(row, "input_tokens"),
                longOrNull(row, "output_tokens"),
                longOrNull(row, "cached_input_tokens"),
                outputMetered);
    }

    private static BenchmarkCost.PriceKey priceKey(String provider, String model) {
        return new BenchmarkCost.PriceKey(provider, model);
    }

    private static Long longOrNull(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column);
        return value == null ? null : ((Number) value).longValue();
    }

    Map<String, Object> audit(List<Map<String, Object>> pairs) {
        var persisted = new LinkedHashMap<String, Object>();
        persisted.put("positiveExtractedPropositions", count("""
                SELECT count(*) FROM event_relation_claims
                WHERE contract_version = 2 AND author_presents_as_explanation
                  AND polarity = 'SUPPORTS' AND NOT negated
                """));
        persisted.put("activeCanonicalPropositions", count("""
                SELECT count(*) FROM event_relation_proposition_links WHERE status = 'ACTIVE'
                """));
        persisted.put("pendingPropositions", count("""
                SELECT count(*) FROM event_relation_proposition_pending
                WHERE status IN ('PENDING_CAUSE_BINDING', 'PENDING_EFFECT_BINDING')
                """));
        persisted.put("selectedCandidates", count("""
                SELECT count(*) FROM candidate_selection_results WHERE selection_status = 'SELECTED'
                """));
        persisted.put("analyses", count("SELECT count(*) FROM causal_analysis_results"));
        persisted.put("decisions", count("SELECT count(*) FROM causal_decisions"));
        persisted.put("reviews", count("SELECT count(*) FROM causal_model_reviews"));

        var observed = new LinkedHashMap<String, Object>();
        observed.put("pairs", pairs.size());
        observed.put(
                "endpointsPresent",
                pairs.stream()
                        .filter(row -> Boolean.TRUE.equals(row.get("endpointsPresent")))
                        .count());
        observed.put(
                "propositions",
                pairs.stream()
                        .filter(row -> Boolean.TRUE.equals(row.get("proposition")))
                        .count());
        observed.put(
                "canonicalPropositions",
                pairs.stream()
                        .filter(row -> Boolean.TRUE.equals(row.get("canonicalProposition")))
                        .count());
        observed.put(
                "pendingPropositions",
                pairs.stream()
                        .filter(row -> Boolean.TRUE.equals(row.get("pendingProposition")))
                        .count());
        var stages = new TreeMap<String, Long>();
        pairs.forEach(row -> stages.merge(String.valueOf(row.get("stage")), 1L, Long::sum));
        observed.put("stages", stages);
        var checks = new LinkedHashMap<String, Object>();
        checks.put(
                "allPairsHaveTerminalReason",
                pairs.stream()
                        .allMatch(row -> row.get("terminalReason") instanceof String reason && !reason.isBlank()));
        checks.put(
                "allPairsHavePropositionState",
                pairs.stream()
                        .allMatch(row -> row.get("proposition") instanceof Boolean
                                && row.get("canonicalProposition") instanceof Boolean
                                && row.get("pendingProposition") instanceof Boolean));
        checks.put(
                "observedPropositionsHavePersistedSourceRows",
                ((long) observed.get("propositions")) == 0
                        || ((long) persisted.get("positiveExtractedPropositions")) > 0);
        checks.put(
                "observedCanonicalLinksHavePersistedSourceRows",
                ((long) observed.get("canonicalPropositions")) == 0
                        || ((long) persisted.get("activeCanonicalPropositions")) > 0);
        checks.put(
                "observedPendingBindingsHavePersistedSourceRows",
                ((long) observed.get("pendingPropositions")) == 0 || ((long) persisted.get("pendingPropositions")) > 0);
        var audit = new LinkedHashMap<String, Object>();
        audit.put("persistedGlobalRows", persisted);
        audit.put("observedPairs", observed);
        audit.put("checks", checks);
        return audit;
    }

    Map<String, Object> graph() {
        try (var session = neo4j.session()) {
            return Map.of(
                    "causalEdges",
                    session.run("MATCH ()-[r:CAUSES|CONTRIBUTES_TO]->() RETURN count(r) AS n")
                            .single()
                            .get("n")
                            .asLong());
        } catch (RuntimeException unavailable) {
            return Map.of("error", unavailable.getClass().getSimpleName());
        }
    }

    CausalBenchmarkGoldEquivalence.AcceptedAudit acceptedRelationAudit(JsonNode dataset, Map<String, UUID> ids) {
        var acceptedRows = new ArrayList<Map<String, Object>>();
        acceptedRows.addAll(db.sql("""
                SELECT DISTINCT hypothesis.source_event_id::text AS source,
                                hypothesis.target_event_id::text AS target,
                                decision.decision_id::text AS decision_id,
                                decision.analysis_id::text AS analysis_id,
                                decision.hypothesis_id::text AS hypothesis_id,
                                decision.candidate_id::text AS candidate_id,
                                decision.authority,
                                decision.accepted_relation_type AS relation_type
                FROM causal_decisions decision
                JOIN relation_hypotheses hypothesis ON hypothesis.hypothesis_id = decision.hypothesis_id
                WHERE decision.outcome = 'ACCEPT'
                  AND hypothesis.latest_decision_id = decision.decision_id
                  AND NOT EXISTS (
                    SELECT 1 FROM relation_hypothesis_reconciliations reconciliation
                    WHERE reconciliation.old_hypothesis_id = hypothesis.hypothesis_id)
                  AND EXISTS (
                    SELECT 1 FROM event_mention_assignments assignment
                    WHERE assignment.event_id = hypothesis.source_event_id AND assignment.active)
                  AND EXISTS (
                    SELECT 1 FROM event_mention_assignments assignment
                    WHERE assignment.event_id = hypothesis.target_event_id AND assignment.active)
                """)
                .query((row, number) -> {
                    var accepted = new LinkedHashMap<String, Object>();
                    accepted.put("decisionFlow", "LEGACY");
                    accepted.put("source", row.getString("source"));
                    accepted.put("target", row.getString("target"));
                    accepted.put("decisionId", row.getString("decision_id"));
                    accepted.put("analysisId", row.getString("analysis_id"));
                    accepted.put("hypothesisId", row.getString("hypothesis_id"));
                    accepted.put("candidateId", row.getString("candidate_id"));
                    accepted.put("authority", row.getString("authority"));
                    accepted.put("relationType", row.getString("relation_type"));
                    return (Map<String, Object>) accepted;
                })
                .list());
        acceptedRows.addAll(db.sql("""
                SELECT DISTINCT CASE WHEN candidate.source_event_id IS NULL
                            THEN 'mention:' || candidate.source_endpoint_id::text
                            ELSE candidate.source_event_id::text END AS source,
                       CASE WHEN candidate.target_event_id IS NULL
                            THEN 'mention:' || candidate.target_endpoint_id::text
                            ELSE candidate.target_event_id::text END AS target,
                       decision.analysis_id::text AS analysis_id,
                       decision.hypothesis_id::text AS hypothesis_id,
                       candidate.candidate_id::text AS candidate_id,
                       candidate.binding_id::text AS binding_id,
                       candidate.proposition_id::text AS proposition_id,
                       candidate.discovery_channel,
                       candidate.source_endpoint_id::text AS source_endpoint_id,
                       candidate.target_endpoint_id::text AS target_endpoint_id,
                       assessment.dossier #>> '{hypothesis,source,statement}' AS source_statement,
                       assessment.dossier #>> '{hypothesis,target,statement}' AS target_statement,
                       decision.authoritative_tier,
                       decision.relation_type,
                       decision.publishable,
                       decision.publication_reason
                FROM causal_open_decisions decision
                JOIN causal_open_candidate_intake intake ON intake.hypothesis_id=decision.hypothesis_id
                JOIN candidate_open_hypotheses candidate ON candidate.candidate_id=intake.candidate_id
                JOIN causal_open_hypothesis_assessments assessment ON assessment.analysis_id=decision.analysis_id
                WHERE decision.outcome IN ('LLM_ACCEPT', 'ACCEPT')
                """)
                .query((row, number) -> {
                    var accepted = new LinkedHashMap<String, Object>();
                    accepted.put("decisionFlow", "OPEN_ENDPOINT");
                    accepted.put("source", row.getString("source"));
                    accepted.put("target", row.getString("target"));
                    accepted.put("analysisId", row.getString("analysis_id"));
                    accepted.put("hypothesisId", row.getString("hypothesis_id"));
                    accepted.put("candidateId", row.getString("candidate_id"));
                    accepted.put("bindingId", row.getString("binding_id"));
                    accepted.put("propositionId", row.getString("proposition_id"));
                    accepted.put("discoveryChannel", row.getString("discovery_channel"));
                    accepted.put("sourceEndpointId", row.getString("source_endpoint_id"));
                    accepted.put("targetEndpointId", row.getString("target_endpoint_id"));
                    accepted.put("sourceStatement", row.getString("source_statement"));
                    accepted.put("targetStatement", row.getString("target_statement"));
                    accepted.put("authoritativeTier", row.getString("authoritative_tier"));
                    accepted.put("relationType", row.getString("relation_type"));
                    accepted.put("publishable", row.getBoolean("publishable"));
                    accepted.put("publicationReason", row.getString("publication_reason"));
                    return (Map<String, Object>) accepted;
                })
                .list());
        return new CausalBenchmarkGoldEquivalence(db, dataset, ids).classifyAccepted(acceptedRows);
    }

    List<Map<String, Object>> pairs(JsonNode dataset, Map<String, UUID> ids) {
        return pairs(dataset, ids, CausalBenchmarkFinalPathAudit.load(db));
    }

    CausalBenchmarkFinalPathAudit finalPathAudit() {
        return CausalBenchmarkFinalPathAudit.load(db);
    }

    List<Map<String, Object>> pairs(
            JsonNode dataset, Map<String, UUID> ids, CausalBenchmarkFinalPathAudit finalPathAudit) {
        var result = new ArrayList<Map<String, Object>>();
        var goldEquivalence = new CausalBenchmarkGoldEquivalence(db, dataset, ids);
        for (var pair : dataset.path("pairs")) {
            var causeTypes = types(pair.path("causeTypes"));
            var effectTypes = types(pair.path("effectTypes"));
            var causeArticle = ids.get(pair.path("cause").asString());
            var effectArticle = ids.get(pair.path("effect").asString());
            var causes = events(causeArticle, causeTypes);
            var effects = events(effectArticle, effectTypes);
            var causeEndpoints = endpoints(dataset, pair.path("cause").asString(), causeArticle, causeTypes);
            var effectEndpoints = endpoints(dataset, pair.path("effect").asString(), effectArticle, effectTypes);
            Map<String, Object> best = null;
            for (var cause : causes) {
                for (var effect : effects) {
                    if (cause.getKey().equals(effect.getKey())) continue;
                    var trace = trace(cause.getKey(), effect.getKey());
                    if (best == null || rank(trace) > rank(best)) best = trace;
                }
            }
            for (var cause : causeEndpoints)
                for (var effect : effectEndpoints) {
                    if (endpointUuid(cause).equals(endpointUuid(effect))) continue;
                    var trace = CausalBenchmarkOpenTrace.read(db, cause, effect);
                    if (best == null || rank(trace) > rank(best)) best = trace;
                }
            var stage = causeEndpoints.isEmpty()
                    ? "NO_CAUSE_ENDPOINT"
                    : effectEndpoints.isEmpty()
                            ? "NO_EFFECT_ENDPOINT"
                            : best == null ? "SAME_EVENT" : String.valueOf(best.get("stage"));
            var row = new LinkedHashMap<String, Object>();
            row.put("id", pair.path("id").asString());
            row.put("label", pair.path("label").asString());
            row.put("cause", pair.path("cause").asString());
            row.put("effect", pair.path("effect").asString());
            row.put("stage", stage);
            row.put("best", best);
            row.put("channel", best == null ? null : best.get("channel"));
            row.put("rank", best == null ? null : best.get("rank"));
            row.put("evidenceLevel", best == null ? null : best.get("evidenceLevel"));
            row.put("tier", best == null ? null : best.get("tier"));
            row.put("costUsd", best == null ? null : best.get("costUsd"));
            row.put("mechanismStepCount", best == null ? 0 : best.getOrDefault("mechanismStepCount", 0));
            row.put("groundedMechanism", best != null && Boolean.TRUE.equals(best.get("groundedMechanism")));
            if ("IMPLICIT_MECHANISM".equals(pair.path("inferenceMode").asString())) {
                var pathAudit = finalPathAudit.find(causeEndpoints, effectEndpoints);
                row.put("finalPathAudit", pathAudit.report());
                row.put("finalPathAuditAccepted", CausalBenchmarkFinalPathAudit.confirmed(pathAudit, best));
                row.put("finalPathAuditDecision", CausalBenchmarkFinalPathAudit.decision(pathAudit, best));
            } else {
                row.put(
                        "finalPathAudit",
                        Map.of(
                                "status",
                                "NOT_APPLICABLE",
                                "graphLoadedOnce",
                                true,
                                "graphEdgeCount",
                                finalPathAudit.edgeCount()));
                row.put("finalPathAuditAccepted", false);
                row.put("finalPathAuditDecision", "NOT_APPLICABLE");
            }
            row.put("funnelLoss", best == null ? stage : best.getOrDefault("funnelLoss", stage));
            row.put(
                    "lastSuccessfulStage",
                    best == null ? "ARTICLE_RETAINED" : best.getOrDefault("lastSuccessfulStage", stage));
            row.put("terminalReason", best == null ? stage : best.getOrDefault("terminalReason", stage));
            var endpointsPresent = !causeEndpoints.isEmpty() && !effectEndpoints.isEmpty();
            row.put("endpointsPresent", endpointsPresent);
            row.put("causeEventId", best == null ? null : best.get("sourceEventId"));
            row.put("effectEventId", best == null ? null : best.get("targetEventId"));
            var propositionTrace = CausalBenchmarkPropositionMatcher.read(db, dataset, pair, ids);
            var proposition = propositionTrace.extracted();
            var anyCanonicalProposition = goldEquivalence.hasActiveCanonicalProposition(pair);
            var canonicalProposition = best != null
                    && goldEquivalence.isActiveCanonicalProposition(
                            best.get("sourceEventId"), best.get("targetEventId"));
            var pending = pendingProposition(causes, effects, false);
            var pendingVisible = pendingProposition(causes, effects, true);
            var candidateBinding = canonicalProposition || pendingVisible;
            row.put("proposition", proposition);
            row.put("propositionTrace", propositionTrace.report());
            row.put("canonicalProposition", canonicalProposition);
            row.put("anyCanonicalProposition", anyCanonicalProposition);
            row.put("pendingProposition", pending);
            row.put("pendingPropositionVisible", pendingVisible);
            row.put("candidateBinding", candidateBinding);
            row.put(
                    "propositionFirstLoss",
                    PropositionLoss.firstStage(
                            proposition,
                            propositionTrace.status(),
                            endpointsPresent,
                            candidateBinding,
                            canonicalProposition));
            row.put(
                    "propositionLoss",
                    proposition
                            ? PropositionLoss.stage(true, pending, pendingVisible, canonicalProposition)
                            : propositionTrace.status());
            var forbidden = Set.of("NONE", "REVERSED", "COMMON_CAUSE", "WRONG_BINDING");
            row.put(
                    "junk",
                    row.get("rank") instanceof Number
                            && forbidden.contains(pair.path("label").asString()));
            result.add(row);
        }
        return result;
    }

    private List<String> endpoints(JsonNode dataset, String articleKey, UUID articleId, List<String> optionalTypes) {
        if (articleId == null) return List.of();
        var statements = new ArrayList<String>();
        for (var article : dataset.path("articles")) {
            if (!articleKey.equals(article.path("id").asString())) continue;
            for (var mention : article.path("expectedMentions")) {
                if (optionalTypes.isEmpty()
                        || optionalTypes.contains(mention.path("type").asString())) {
                    statements.add(mention.path("statement").asString());
                }
            }
            break;
        }
        if (statements.isEmpty())
            return events(articleId, optionalTypes).stream()
                    .map(Map.Entry::getKey)
                    .toList();
        var gold = new CausalBenchmarkEndpointMatcher.Gold(articleId, Set.copyOf(optionalTypes), statements);
        return db
                .sql("""
                SELECT m.id::text AS mention_id, assignment.event_id::text AS event_id, event.canonical_type,
                       m.raw_type_label, m.statement, m.mention_key
                FROM event_extraction_runs run
                JOIN event_mentions m ON m.extraction_run_id=run.id
                LEFT JOIN event_mention_assignments assignment ON assignment.mention_id=m.id AND assignment.active
                LEFT JOIN events event ON event.id=assignment.event_id
                WHERE run.article_id=:article ORDER BY m.mention_index
                """)
                .param("article", articleId)
                .query((row, number) -> {
                    var endpoint = new CausalBenchmarkEndpointMatcher.Observed(
                            "mention:" + row.getString("mention_id"),
                            articleId,
                            row.getString("canonical_type"),
                            row.getString("raw_type_label"),
                            row.getString("statement"),
                            row.getString("mention_key"));
                    if (!CausalBenchmarkEndpointMatcher.match(gold, endpoint).matched()) return List.<String>of();
                    var aliases = new ArrayList<String>();
                    aliases.add(endpoint.endpointId());
                    if (row.getString("event_id") != null) aliases.add(row.getString("event_id"));
                    return List.copyOf(aliases);
                })
                .list()
                .stream()
                .flatMap(List::stream)
                .distinct()
                .toList();
    }

    private static UUID endpointUuid(String value) {
        return UUID.fromString(value.startsWith("mention:") ? value.substring("mention:".length()) : value);
    }

    private Map<String, Object> trace(String source, String target) {
        var row = new LinkedHashMap<String, Object>();
        row.put("sourceEventId", source);
        row.put("targetEventId", target);
        var candidate = db.sql("""
                SELECT status FROM causal_candidates
                WHERE source_event_id = CAST(:s AS UUID) AND target_event_id = CAST(:t AS UUID)
                ORDER BY activated_at DESC NULLS LAST LIMIT 1
                """)
                .param("s", source)
                .param("t", target)
                .query(String.class)
                .optional();
        row.put("candidate", candidate.orElse(null));
        var selection = db.sql("""
                SELECT selection_status, origin, rank, reason_codes::text
                FROM candidate_selection_results
                WHERE source_event_id = CAST(:s AS UUID) AND target_event_id = CAST(:t AS UUID)
                ORDER BY created_at DESC LIMIT 1
                """)
                .param("s", source)
                .param("t", target)
                .query((rs, n) -> {
                    var found = new LinkedHashMap<String, Object>();
                    found.put("status", rs.getString("selection_status"));
                    found.put("origin", rs.getString("origin"));
                    found.put("rank", rs.getObject("rank") == null ? null : rs.getInt("rank"));
                    found.put("reasonCodes", rs.getString("reason_codes"));
                    return (Map<String, Object>) found;
                })
                .optional();
        row.put("selection", selection.orElse(null));
        selection.ifPresent(found -> {
            row.put("channel", found.get("origin"));
            row.put("rank", found.get("rank"));
        });
        var groupPairs = db.sql("""
                SELECT g.target_generation || ':' || g.status || ':pair=' || coalesce(p.status, '-')
                       || coalesce(':pairError=' || p.last_error_code, '')
                       || coalesce(':groupError=' || g.last_error_code, '')
                FROM causal_target_groups g
                LEFT JOIN causal_group_pairs p
                  ON p.group_id = g.group_id AND p.source_event_id = CAST(:s AS UUID)
                WHERE g.target_event_id = CAST(:t AS UUID)
                ORDER BY g.target_generation
                """)
                .param("s", source)
                .param("t", target)
                .query(String.class)
                .list();
        row.put("analysisGroups", groupPairs);
        var discoveryRun = db.sql("""
                SELECT 'generation=' || r.target_generation
                       || ':ineligible=' || r.ineligible_counts::text
                       || ':funnel=' || r.funnel::text
                       || ':targetError=' || coalesce(s.last_error_code, '-')
                FROM candidate_search_runs r
                LEFT JOIN candidate_target_state s ON s.target_event_id = r.target_event_id
                WHERE r.target_event_id = CAST(:t AS UUID)
                ORDER BY r.created_at DESC LIMIT 1
                """).param("t", target).query(String.class).optional();
        row.put("discoveryRun", discoveryRun.orElse(null));
        var analysis = db.sql("""
                WITH latest_analysis AS (
                    SELECT conclusion || ':' || coalesce(
                               result #> '{assessment,reasonCodes}', '[]'::jsonb)::text AS summary,
                           coalesce(jsonb_array_length(result #> '{assessment,mechanismChain}'), 0) AS step_count,
                           coalesce(jsonb_array_length(result #> '{assessment,mechanismChain}'), 0) > 0
                           AND NOT EXISTS (
                               SELECT 1 FROM jsonb_array_elements(
                                   coalesce(result #> '{assessment,mechanismChain}', '[]'::jsonb)) step
                               WHERE step ->> 'support' = 'HYPOTHETICAL'
                                  OR jsonb_array_length(coalesce(step -> 'evidenceIds', '[]'::jsonb)) = 0
                           ) AS grounded
                    FROM causal_analysis_results
                    WHERE source_event_id = CAST(:s AS UUID) AND target_event_id = CAST(:t AS UUID)
                    ORDER BY completed_at DESC LIMIT 1
                ), latest_accepted_review AS (
                    SELECT coalesce(jsonb_array_length(
                                   review.result #> '{finalAdjudication,mechanismSteps}'), 0) AS step_count,
                           coalesce(jsonb_array_length(
                                   review.result #> '{finalAdjudication,mechanismSteps}'), 0) > 0
                           AND NOT EXISTS (
                               SELECT 1 FROM jsonb_array_elements(coalesce(
                                   review.result #> '{finalAdjudication,mechanismSteps}', '[]'::jsonb)) step
                               WHERE step ->> 'supportBasis' <> 'CASE_EVIDENCE'
                                  OR jsonb_array_length(coalesce(step -> 'evidenceIds', '[]'::jsonb)) = 0
                           ) AS grounded
                    FROM causal_model_reviews review
                    JOIN relation_hypotheses hypothesis ON hypothesis.hypothesis_id = review.hypothesis_id
                    WHERE hypothesis.source_event_id = CAST(:s AS UUID)
                      AND hypothesis.target_event_id = CAST(:t AS UUID)
                      AND review.outcome = 'LLM_ACCEPT'
                    ORDER BY review.reviewed_at DESC LIMIT 1
                )
                SELECT analysis.summary,
                       greatest(analysis.step_count, coalesce(review.step_count, 0)) AS step_count,
                       CASE WHEN coalesce(review.step_count, 0) > analysis.step_count
                            THEN review.grounded ELSE analysis.grounded END AS grounded
                FROM latest_analysis analysis LEFT JOIN latest_accepted_review review ON TRUE
                """)
                .param("s", source)
                .param("t", target)
                .query((rs, n) ->
                        new AnalysisTrace(rs.getString("summary"), rs.getInt("step_count"), rs.getBoolean("grounded")))
                .optional();
        row.put("analysis", analysis.map(AnalysisTrace::summary).orElse(null));
        row.put("mechanismStepCount", analysis.map(AnalysisTrace::stepCount).orElse(0));
        row.put("groundedMechanism", analysis.map(AnalysisTrace::grounded).orElse(false));
        var hypothesis = db.sql("""
                SELECT hypothesis_id FROM relation_hypotheses
                WHERE source_event_id = CAST(:s AS UUID) AND target_event_id = CAST(:t AS UUID)
                """)
                .param("s", source)
                .param("t", target)
                .query(UUID.class)
                .optional();
        var decisions = hypothesis
                .map(id -> db.sql("""
                SELECT outcome || ':' || authority || ':' || reason_codes::text
                       || ':evidence=' || coalesce(evidence_level, '-')
                FROM causal_decisions
                WHERE hypothesis_id = :h ORDER BY decision_version
                """).param("h", id).query(String.class).list())
                .orElse(List.of());
        var reviews = hypothesis
                .map(id -> db.sql("""
                SELECT model_tier || ':' || outcome
                       || ':decision=' || decision_reason_codes::text
                       || ':blocks=' || hard_block_codes::text
                FROM causal_model_reviews
                WHERE hypothesis_id = :h ORDER BY reviewed_at
                """).param("h", id).query(String.class).list())
                .orElse(List.of());
        row.put("hypothesisId", hypothesis.map(UUID::toString).orElse(null));
        row.put("decisions", decisions);
        row.put("reviews", reviews);
        var decisionDetails = hypothesis
                .map(id -> db.sql("""
                SELECT decision_version, outcome, authority, reason_codes::text AS reasons,
                       evidence_level, decided_at
                FROM causal_decisions WHERE hypothesis_id = :h ORDER BY decision_version
                """)
                        .param("h", id)
                        .query((rs, n) -> {
                            var detail = new LinkedHashMap<String, Object>();
                            detail.put("version", rs.getLong("decision_version"));
                            detail.put("outcome", rs.getString("outcome"));
                            detail.put("authority", rs.getString("authority"));
                            detail.put("reasonCodes", rs.getString("reasons"));
                            detail.put("evidenceLevel", rs.getString("evidence_level"));
                            detail.put("decidedAt", rs.getObject("decided_at").toString());
                            return (Map<String, Object>) detail;
                        })
                        .list())
                .orElse(List.of());
        row.put("decisionDetails", decisionDetails);
        var reviewDetails = hypothesis
                .map(id -> db.sql("""
                SELECT model_tier, outcome, escalation_reason_codes::text AS escalation,
                       decision_reason_codes::text AS reasons, hard_block_codes::text AS blocks,
                       reviewed_at
                FROM causal_model_reviews WHERE hypothesis_id = :h ORDER BY reviewed_at
                """)
                        .param("h", id)
                        .query((rs, n) -> {
                            var detail = new LinkedHashMap<String, Object>();
                            detail.put("tier", rs.getString("model_tier"));
                            detail.put("outcome", rs.getString("outcome"));
                            detail.put("escalationReasonCodes", rs.getString("escalation"));
                            detail.put("decisionReasonCodes", rs.getString("reasons"));
                            detail.put("hardBlockCodes", rs.getString("blocks"));
                            detail.put("reviewedAt", rs.getObject("reviewed_at").toString());
                            return (Map<String, Object>) detail;
                        })
                        .list())
                .orElse(List.of());
        row.put("reviewDetails", reviewDetails);
        var latest = decisions.isEmpty() ? null : decisions.getLast();
        row.put(
                "verdict",
                latest == null
                        ? "NO_DECISION"
                        : latest.startsWith("ACCEPT:POLICY")
                                ? "ACCEPTED_POLICY"
                                : latest.startsWith("ACCEPT:LLM")
                                        ? "ACCEPTED_LLM_SHADOW"
                                        : latest.startsWith("REJECT") ? "REJECTED" : "DEFERRED");
        var stage = !reviews.isEmpty()
                ? "REVIEWED"
                : latest != null
                        ? "DECIDED"
                        : analysis.isPresent() ? "ANALYZED" : candidate.isPresent() ? "CANDIDATE" : "NO_CANDIDATE";
        row.put("stage", stage);
        row.put(
                "lastSuccessfulStage",
                "NO_CANDIDATE".equals(stage)
                        ? selection.isPresent() ? "DISCOVERY_EVALUATED" : "ENDPOINTS_RETAINED"
                        : stage);
        var terminalReason = terminalReason(
                stage,
                selection.orElse(null),
                candidate.orElse(null),
                analysis.map(AnalysisTrace::summary).orElse(null),
                decisions,
                reviews,
                groupPairs);
        if ("NO_CANDIDATE".equals(stage) && selection.isEmpty()) {
            terminalReason += ":" + discoveryRun.orElse("NO_TARGET_RUN");
        }
        row.put("terminalReason", terminalReason);
        row.put("funnelLoss", terminalReason);
        if (!reviewDetails.isEmpty()) row.put("tier", reviewDetails.getLast().get("tier"));
        if (!decisionDetails.isEmpty())
            row.put("evidenceLevel", decisionDetails.getLast().get("evidenceLevel"));
        return row;
    }

    private record AnalysisTrace(String summary, int stepCount, boolean grounded) {}

    static String terminalReason(
            String stage,
            Map<String, Object> selection,
            String candidate,
            String analysis,
            List<String> decisions,
            List<String> reviews,
            List<String> groupPairs) {
        return switch (stage) {
            case "REVIEWED" -> "REVIEW:" + reviews.getLast();
            case "DECIDED" -> "DECISION:" + decisions.getLast();
            case "ANALYZED" -> "ANALYSIS:" + analysis;
            case "CANDIDATE" -> groupPairs.isEmpty() ? "CANDIDATE:" + candidate : "CAUSALITY:" + groupPairs.getLast();
            case "NO_CANDIDATE" ->
                selection == null
                        ? "DISCOVERY:NO_SELECTION_RECORD"
                        : "DISCOVERY:" + selection.get("status") + ":" + selection.get("reasonCodes");
            default -> stage;
        };
    }

    /** A pending canonical binding. Visible means its unresolved side still has an admissible endpoint. */
    private boolean pendingProposition(
            List<Map.Entry<String, String>> causes, List<Map.Entry<String, String>> effects, boolean visible) {
        if (causes.isEmpty() || effects.isEmpty()) return false;
        var causeIds =
                causes.stream().map(entry -> UUID.fromString(entry.getKey())).toList();
        var effectIds =
                effects.stream().map(entry -> UUID.fromString(entry.getKey())).toList();
        if (!visible) {
            var ids = new ArrayList<UUID>(causeIds);
            ids.addAll(effectIds);
            return db.sql("""
                    SELECT count(*) FROM event_relation_proposition_pending
                    WHERE status IN ('PENDING_CAUSE_BINDING', 'PENDING_EFFECT_BINDING')
                      AND resolved_event_id IN (:ids)
                    """).param("ids", ids).query(Long.class).single() > 0;
        }
        return db.sql("""
                SELECT count(*) FROM event_relation_proposition_pending pending
                WHERE pending.status IN ('PENDING_CAUSE_BINDING', 'PENDING_EFFECT_BINDING')
                  AND (
                    (pending.unresolved_side = 'EFFECT' AND pending.resolved_event_id IN (:causes)
                      AND pending.admissible_event_ids && CAST(:effectArray AS uuid[]))
                    OR (pending.unresolved_side = 'CAUSE' AND pending.resolved_event_id IN (:effects)
                      AND pending.admissible_event_ids && CAST(:causeArray AS uuid[]))
                  )
                """)
                        .param("causes", causeIds)
                        .param("effects", effectIds)
                        .param("effectArray", uuidArray(effectIds))
                        .param("causeArray", uuidArray(causeIds))
                        .query(Long.class)
                        .single()
                > 0;
    }

    private static String uuidArray(List<UUID> ids) {
        return "{" + ids.stream().map(UUID::toString).collect(Collectors.joining(",")) + "}";
    }

    private List<Map.Entry<String, String>> events(UUID articleId, List<String> wanted) {
        if (articleId == null) return List.of();
        return db
                .sql("""
                SELECT DISTINCT a.event_id::text AS id, e.canonical_type AS type
                FROM event_extraction_runs r
                JOIN event_mentions m ON m.extraction_run_id = r.id
                JOIN event_mention_assignments a ON a.mention_id = m.id AND a.active
                JOIN events e ON e.id = a.event_id
                WHERE r.article_id = :id
                """)
                .param("id", articleId)
                .query((rs, n) -> Map.entry(rs.getString("id"), rs.getString("type")))
                .list()
                .stream()
                .filter(event -> wanted.isEmpty() || wanted.contains(event.getValue()))
                .toList();
    }

    private static int rank(Map<String, Object> trace) {
        var verdict = switch (String.valueOf(trace.get("verdict"))) {
            case "ACCEPTED_POLICY" -> 50;
            case "ACCEPTED_LLM_SHADOW" -> 40;
            case "DEFERRED" -> 20;
            case "REJECTED" -> 10;
            default -> 0;
        };
        var stage = switch (String.valueOf(trace.get("stage"))) {
            case "REVIEWED" -> 4;
            case "DECIDED" -> 3;
            case "ANALYZED" -> 2;
            case "CANDIDATE" -> 1;
            default -> 0;
        };
        return verdict + stage;
    }

    private static List<String> types(JsonNode node) {
        var result = new ArrayList<String>();
        node.forEach(type -> result.add(type.asString()));
        return result;
    }

    private long count(String sql) {
        return db.sql(sql).query(Long.class).single();
    }
}
