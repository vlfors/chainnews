package dev.vlfors.chainnews;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Reads one source-bound open-endpoint candidate through assessment, review and decision. */
final class CausalBenchmarkOpenTrace {
    private CausalBenchmarkOpenTrace() {}

    static Map<String, Object> read(JdbcClient db, String source, String target) {
        var sourceId = endpointUuid(source);
        var targetId = endpointUuid(target);
        var candidate = db.sql("""
                SELECT candidate.candidate_id, candidate.status, candidate.discovery_channel,
                       candidate.source_endpoint_id, candidate.target_endpoint_id,
                       candidate.source_event_id, candidate.target_event_id, intake.hypothesis_id
                FROM candidate_open_hypotheses candidate
                LEFT JOIN causal_open_candidate_intake intake ON intake.candidate_id=candidate.candidate_id
                WHERE (candidate.source_endpoint_id=:source OR candidate.source_event_id=:source)
                  AND (candidate.target_endpoint_id=:target OR candidate.target_event_id=:target)
                ORDER BY CASE WHEN candidate.status='ACTIVE' THEN 0 ELSE 1 END,
                         CASE WHEN candidate.source_endpoint_id=:source THEN 0 ELSE 1 END
                           + CASE WHEN candidate.target_endpoint_id=:target THEN 0 ELSE 1 END,
                         candidate.binding_version DESC, candidate.candidate_id
                LIMIT 1
                """)
                .param("source", sourceId)
                .param("target", targetId)
                .query((row, number) -> new Candidate(
                        row.getObject("candidate_id", UUID.class),
                        row.getString("status"),
                        row.getString("discovery_channel"),
                        row.getObject("source_endpoint_id", UUID.class),
                        row.getObject("target_endpoint_id", UUID.class),
                        row.getObject("source_event_id", UUID.class),
                        row.getObject("target_event_id", UUID.class),
                        row.getObject("hypothesis_id", UUID.class)))
                .optional();
        if (candidate.isEmpty())
            return Map.of(
                    "stage",
                    "NO_CANDIDATE",
                    "sourceEventId",
                    source,
                    "targetEventId",
                    target,
                    "funnelLoss",
                    "OPEN_NOT_DISCOVERED");
        var current = candidate.orElseThrow();
        var trace = new LinkedHashMap<String, Object>();
        trace.put("sourceEventId", runtimeEndpoint(current.sourceEventId(), current.sourceEndpointId()));
        trace.put("targetEventId", runtimeEndpoint(current.targetEventId(), current.targetEndpointId()));
        trace.put("sourceEndpointId", current.sourceEndpointId().toString());
        trace.put("targetEndpointId", current.targetEndpointId().toString());
        trace.put("candidate", current.status());
        trace.put("candidateId", current.id().toString());
        trace.put("channel", current.channel());
        trace.put("rank", 1);
        trace.put("openPath", true);
        if (current.hypothesisId() == null) {
            trace.put("stage", "CANDIDATE");
            trace.put("funnelLoss", "OPEN_AWAITING_HYDRATION");
            return trace;
        }
        trace.put("hypothesisId", current.hypothesisId().toString());
        var assessment = db.sql("""
                SELECT analysis_id FROM causal_open_hypothesis_assessments
                WHERE hypothesis_id=:id ORDER BY completed_at DESC LIMIT 1
                """)
                .param("id", current.hypothesisId())
                .query(UUID.class)
                .optional();
        if (assessment.isEmpty()) {
            trace.put("stage", "CANDIDATE");
            trace.put("funnelLoss", "OPEN_ANALYSIS_PENDING");
            return trace;
        }
        var analysisId = assessment.orElseThrow();
        trace.put("analysisId", analysisId.toString());
        var reviews = db.sql("""
                SELECT tier || ':' || (verdict->>'outcome')
                FROM causal_open_model_reviews WHERE analysis_id=:id ORDER BY completed_at
                """).param("id", analysisId).query(String.class).list();
        var decision = db.sql("""
                SELECT outcome, authoritative_tier, publishable, publication_reason
                FROM causal_open_decisions WHERE analysis_id=:id
                """)
                .param("id", analysisId)
                .query((row, number) -> new Decision(
                        row.getString("outcome"),
                        row.getString("authoritative_tier"),
                        row.getBoolean("publishable"),
                        row.getString("publication_reason")))
                .optional();
        trace.put("reviews", reviews);
        trace.put("reviewDetails", reviews);
        if (decision.isPresent()) {
            var value = decision.orElseThrow();
            var decisions = List.of(value.outcome() + ":LLM:" + value.reason());
            trace.put("decisions", decisions);
            trace.put("decisionDetails", decisions);
            trace.put("tier", value.tier());
            trace.put("verdict", verdict(value.outcome()));
            trace.put("stage", reviews.isEmpty() ? "DECIDED" : "REVIEWED");
            trace.put("funnelLoss", "OPEN_DECISION:" + value.outcome() + ":" + value.reason());
            return trace;
        }
        trace.put("decisions", List.of());
        trace.put("decisionDetails", List.of());
        trace.put("verdict", "NO_DECISION");
        trace.put("stage", reviews.isEmpty() ? "ANALYZED" : "REVIEWED");
        trace.put("tier", reviews.isEmpty() ? null : reviews.getLast().split(":", 2)[0]);
        trace.put("funnelLoss", reviews.isEmpty() ? "OPEN_ANALYZED" : "OPEN_REVIEW_WITHOUT_DECISION");
        return trace;
    }

    private static String verdict(String outcome) {
        return switch (outcome) {
            case "LLM_ACCEPT", "ACCEPT" -> "ACCEPTED_LLM_SHADOW";
            case "LLM_REJECT", "REJECT" -> "REJECTED";
            default -> "DEFERRED";
        };
    }

    private static UUID endpointUuid(String value) {
        return UUID.fromString(value.startsWith("mention:") ? value.substring("mention:".length()) : value);
    }

    private static String runtimeEndpoint(UUID eventId, UUID endpointId) {
        return eventId == null ? "mention:" + endpointId : eventId.toString();
    }

    private record Candidate(
            UUID id,
            String status,
            String channel,
            UUID sourceEndpointId,
            UUID targetEndpointId,
            UUID sourceEventId,
            UUID targetEventId,
            UUID hypothesisId) {}

    private record Decision(String outcome, String tier, boolean publishable, String reason) {}
}
