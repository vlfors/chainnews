package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSemanticHypothesisStore;
import dev.vlfors.chainnews.candidates.targetsets.CandidateOpenHypothesisChanged;
import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointDiscoveryReader;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Types;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Repository
class JdbcCandidateSemanticHypothesisStore implements CandidateSemanticHypothesisStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    JdbcCandidateSemanticHypothesisStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional
    public List<Outcome> apply(
            UUID runId,
            CausalEndpointDiscoveryReader.SearchResult search,
            int selectionLimit,
            double minimumSimilarity,
            UUID correlationId,
            UUID causationId,
            Instant occurredAt) {
        return apply(
                runId,
                search,
                selectionLimit,
                minimumSimilarity,
                CandidateOpenHypothesisChanged.SEMANTIC,
                correlationId,
                causationId,
                occurredAt);
    }

    @Override
    @Transactional
    public List<Outcome> applyImpact(
            UUID runId,
            CausalEndpointDiscoveryReader.SearchResult search,
            int selectionLimit,
            UUID correlationId,
            UUID causationId,
            Instant occurredAt) {
        return apply(
                runId,
                search,
                selectionLimit,
                0.0,
                CandidateOpenHypothesisChanged.IMPACT_EXPOSURE,
                correlationId,
                causationId,
                occurredAt);
    }

    private List<Outcome> apply(
            UUID runId,
            CausalEndpointDiscoveryReader.SearchResult search,
            int selectionLimit,
            double minimumScore,
            String channel,
            UUID correlationId,
            UUID causationId,
            Instant occurredAt) {
        if (selectionLimit <= 0 || selectionLimit > 100) {
            throw new IllegalArgumentException("selectionLimit must be within [1,100]");
        }
        jdbc.sql("""
                INSERT INTO candidate_open_discovery_runs(run_id,target_endpoint_id,channel,corpus_watermark,
                    audit_limit,selection_limit,minimum_score,considered_count,eligible_count,completion_code,
                    correlation_id,created_at)
                VALUES (:run,:target,:channel,:watermark,:audit,:selection,:minimum,:considered,:eligible,
                    :completion,:correlation,:at) ON CONFLICT (run_id) DO NOTHING
                """)
                .param("run", runId)
                .param("target", search.targetMentionId())
                .param("channel", channel)
                .param("watermark", search.corpusWatermark())
                .param("audit", search.auditLimit())
                .param("selection", selectionLimit)
                .param("minimum", minimumScore)
                .param("considered", search.consideredCount())
                .param("eligible", search.eligibleCount())
                .param("completion", search.completionCode())
                .param("correlation", correlationId)
                .param("at", occurredAt.atOffset(ZoneOffset.UTC))
                .update();
        var outcomes = new ArrayList<Outcome>();
        for (var discovery : search.discoveries()) {
            var selected = discovery.rank() <= selectionLimit;
            audit(runId, discovery, selected, channel);
            outcomes.add(
                    selected ? select(discovery, channel, correlationId, causationId, occurredAt) : Outcome.RANKED_OUT);
        }
        return List.copyOf(outcomes);
    }

    private Outcome select(
            CausalEndpointDiscoveryReader.Discovery discovery,
            String channel,
            UUID correlationId,
            UUID causationId,
            Instant occurredAt) {
        var prefix = CandidateOpenHypothesisChanged.SEMANTIC.equals(channel) ? "semantic" : "impact";
        var bindingId = id(prefix + "-binding-v1|" + discovery.source().endpointId() + "|"
                + discovery.target().endpointId());
        var candidateId = id("causal-open-candidate-v1|" + bindingId);
        var propositionId = id(prefix + "-hypothesis-proposition-v1|" + bindingId);
        var fingerprint = sha256(prefix + "-hypothesis-v1|" + discovery.source().materialFingerprint() + "|"
                + discovery.target().materialFingerprint());
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('candidate-open:' || :id, 0))")
                .param("id", bindingId.toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        var current = jdbc.sql("""
                SELECT evaluation_fingerprint,binding_version FROM candidate_open_hypotheses WHERE binding_id=:id
                """)
                .param("id", bindingId)
                .query((row, number) ->
                        new Current(row.getString("evaluation_fingerprint").strip(), row.getLong("binding_version")))
                .optional();
        if (current.isPresent() && current.orElseThrow().fingerprint().equals(fingerprint)) return Outcome.UNCHANGED;
        var version = current.map(value -> value.version() + 1).orElse(1L);
        jdbc.sql("""
                INSERT INTO candidate_open_hypotheses(
                    binding_id,candidate_id,proposition_id,status,source_endpoint_id,source_endpoint_kind,
                    source_event_id,target_endpoint_id,target_endpoint_kind,target_event_id,source_endpoint,
                    target_endpoint,admissible_event_ids,evaluation_fingerprint,binding_version,
                    discovery_channel,discovery_state,correlation_id,causation_id,updated_at)
                VALUES (:binding,:candidate,:proposition,'ACTIVE',:sourceId,:sourceKind,:sourceEvent,
                    :targetId,:targetKind,:targetEvent,CAST(:source AS JSONB),CAST(:target AS JSONB),'{}',
                    :fingerprint,:version,:channel,'QUEUED',:correlation,:causation,:at)
                ON CONFLICT (binding_id) DO UPDATE SET source_endpoint_kind=EXCLUDED.source_endpoint_kind,
                    source_event_id=EXCLUDED.source_event_id,target_endpoint_kind=EXCLUDED.target_endpoint_kind,
                    target_event_id=EXCLUDED.target_event_id,source_endpoint=EXCLUDED.source_endpoint,
                    target_endpoint=EXCLUDED.target_endpoint,evaluation_fingerprint=EXCLUDED.evaluation_fingerprint,
                    binding_version=EXCLUDED.binding_version,discovery_channel=EXCLUDED.discovery_channel,
                    correlation_id=EXCLUDED.correlation_id,
                    causation_id=EXCLUDED.causation_id,updated_at=EXCLUDED.updated_at
                """)
                .param("binding", bindingId)
                .param("candidate", candidateId)
                .param("proposition", propositionId)
                .param("sourceId", discovery.source().endpointId())
                .param("sourceKind", discovery.source().kind().name())
                .param("sourceEvent", discovery.source().eventId(), Types.OTHER)
                .param("targetId", discovery.target().endpointId())
                .param("targetKind", discovery.target().kind().name())
                .param("targetEvent", discovery.target().eventId(), Types.OTHER)
                .param("source", json.writeValueAsString(discovery.source()))
                .param("target", json.writeValueAsString(discovery.target()))
                .param("fingerprint", fingerprint)
                .param("version", version)
                .param("channel", channel)
                .param("correlation", correlationId)
                .param("causation", causationId)
                .param("at", occurredAt.atOffset(ZoneOffset.UTC))
                .update();
        publish(new CandidateOpenHypothesisChanged(
                UUID.randomUUID(),
                candidateId,
                bindingId,
                propositionId,
                CandidateOpenHypothesisChanged.Status.ACTIVE,
                discovery.source(),
                discovery.target(),
                fingerprint,
                version,
                channel,
                correlationId,
                causationId,
                occurredAt,
                CandidateOpenHypothesisChanged.CURRENT_SCHEMA_VERSION));
        return Outcome.APPLIED;
    }

    private void audit(
            UUID runId, CausalEndpointDiscoveryReader.Discovery discovery, boolean selected, String channel) {
        jdbc.sql("""
                INSERT INTO candidate_open_discovery_results(run_id,source_endpoint_id,target_endpoint_id,
                    source_event_id,target_event_id,channel,rank,score,state,reason_code)
                VALUES (:run,:source,:target,:sourceEvent,:targetEvent,:channel,:rank,:score,:state,:reason)
                ON CONFLICT (run_id,source_endpoint_id,target_endpoint_id,channel) DO NOTHING
                """)
                .param("run", runId)
                .param("source", discovery.source().endpointId())
                .param("target", discovery.target().endpointId())
                .param("sourceEvent", discovery.source().eventId(), Types.OTHER)
                .param("targetEvent", discovery.target().eventId(), Types.OTHER)
                .param("channel", channel)
                .param("rank", discovery.rank())
                .param("score", discovery.score())
                .param("state", selected ? "FOUND_SELECTED" : "FOUND_RANKED_OUT")
                .param("reason", selected ? "WITHIN_CHANNEL_CAPACITY" : "CHANNEL_CAPACITY_EXHAUSTED")
                .update();
    }

    private void publish(CandidateOpenHypothesisChanged event) {
        jdbc.sql("""
                INSERT INTO outbox_events(event_id,aggregate_type,aggregate_id,aggregate_version,event_type,topic,
                    partition_key,correlation_id,causation_id,schema_version,payload,status,attempt_count,
                    available_at,created_at)
                VALUES (:message,'CAUSAL_OPEN_CANDIDATE',:candidate,:version,:eventType,:topic,:partition,
                    :correlation,:causation,:schema,CAST(:payload AS JSONB),'PENDING',0,:at,:at)
                """)
                .param("message", event.messageId())
                .param("candidate", event.candidateId())
                .param("version", event.lifecycleVersion())
                .param("eventType", CandidateOpenHypothesisChanged.EVENT_TYPE)
                .param("topic", CandidateOpenHypothesisChanged.TOPIC)
                .param("partition", event.candidateId().toString())
                .param("correlation", event.correlationId())
                .param("causation", event.causationId())
                .param("schema", event.schemaVersion())
                .param("payload", json.writeValueAsString(event))
                .param("at", event.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    private static UUID id(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Current(String fingerprint, long version) {}
}
