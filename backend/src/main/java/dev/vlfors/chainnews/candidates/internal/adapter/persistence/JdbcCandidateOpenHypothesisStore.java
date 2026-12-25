package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateOpenHypothesisStore;
import dev.vlfors.chainnews.candidates.targetsets.CandidateOpenHypothesisChanged;
import dev.vlfors.chainnews.events.causalendpoints.OpenCausalPropositionChanged;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Types;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Repository
class JdbcCandidateOpenHypothesisStore implements CandidateOpenHypothesisStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    JdbcCandidateOpenHypothesisStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional
    public Outcome apply(OpenCausalPropositionChanged changed) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('candidate-open:' || :id, 0))")
                .param("id", changed.bindingId().toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        if (jdbc.sql("SELECT 1 FROM candidate_open_hypothesis_inbox WHERE message_id=:id")
                .param("id", changed.messageId())
                .query(Integer.class)
                .optional()
                .isPresent()) {
            return Outcome.DUPLICATE;
        }
        var currentVersion =
                jdbc.sql("""
                SELECT binding_version FROM candidate_open_hypotheses WHERE binding_id=:id
                """).param("id", changed.bindingId()).query(Long.class).optional();
        if (currentVersion.isPresent() && currentVersion.orElseThrow() >= changed.bindingVersion()) {
            inbox(changed);
            return Outcome.STALE;
        }
        var candidateId = candidateId(changed.bindingId());
        var status = changed.active() ? "ACTIVE" : "RETIRED";
        var state = changed.active() ? "QUEUED" : "RETIRED";
        jdbc.sql("""
                INSERT INTO candidate_open_hypotheses(
                    binding_id,candidate_id,proposition_id,status,source_endpoint_id,source_endpoint_kind,
                    source_event_id,target_endpoint_id,target_endpoint_kind,target_event_id,source_endpoint,
                    target_endpoint,admissible_event_ids,evaluation_fingerprint,binding_version,
                    discovery_channel,discovery_state,correlation_id,causation_id,updated_at)
                VALUES (:binding,:candidate,:proposition,:status,:sourceId,:sourceKind,:sourceEvent,
                    :targetId,:targetKind,:targetEvent,CAST(:source AS JSONB),CAST(:target AS JSONB),
                    CAST(:admissible AS UUID[]),:fingerprint,:version,:channel,:state,:correlation,:causation,:at)
                ON CONFLICT (binding_id) DO UPDATE SET proposition_id=EXCLUDED.proposition_id,
                    status=EXCLUDED.status,source_endpoint_id=EXCLUDED.source_endpoint_id,
                    source_endpoint_kind=EXCLUDED.source_endpoint_kind,source_event_id=EXCLUDED.source_event_id,
                    target_endpoint_id=EXCLUDED.target_endpoint_id,target_endpoint_kind=EXCLUDED.target_endpoint_kind,
                    target_event_id=EXCLUDED.target_event_id,source_endpoint=EXCLUDED.source_endpoint,
                    target_endpoint=EXCLUDED.target_endpoint,admissible_event_ids=EXCLUDED.admissible_event_ids,
                    evaluation_fingerprint=EXCLUDED.evaluation_fingerprint,binding_version=EXCLUDED.binding_version,
                    discovery_state=EXCLUDED.discovery_state,correlation_id=EXCLUDED.correlation_id,
                    causation_id=EXCLUDED.causation_id,updated_at=EXCLUDED.updated_at
                """)
                .param("binding", changed.bindingId())
                .param("candidate", candidateId)
                .param("proposition", changed.propositionId())
                .param("status", status)
                .param("sourceId", changed.source().endpointId())
                .param("sourceKind", changed.source().kind().name())
                .param("sourceEvent", changed.source().eventId(), Types.OTHER)
                .param("targetId", changed.target().endpointId())
                .param("targetKind", changed.target().kind().name())
                .param("targetEvent", changed.target().eventId(), Types.OTHER)
                .param("source", json.writeValueAsString(changed.source()))
                .param("target", json.writeValueAsString(changed.target()))
                .param("admissible", uuidArray(changed.admissibleEventIds()))
                .param("fingerprint", changed.bindingFingerprint())
                .param("version", changed.bindingVersion())
                .param("channel", CandidateOpenHypothesisChanged.EXPLICIT_PROPOSITION)
                .param("state", state)
                .param("correlation", changed.correlationId())
                .param("causation", changed.causationId())
                .param("at", changed.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
        inbox(changed);
        publish(changed, candidateId, status);
        return Outcome.APPLIED;
    }

    private void inbox(OpenCausalPropositionChanged changed) {
        jdbc.sql("""
                INSERT INTO candidate_open_hypothesis_inbox(message_id,binding_id,binding_version,received_at)
                VALUES (:message,:binding,:version,:at)
                """)
                .param("message", changed.messageId())
                .param("binding", changed.bindingId())
                .param("version", changed.bindingVersion())
                .param("at", changed.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    private void publish(OpenCausalPropositionChanged changed, UUID candidateId, String status) {
        var event = new CandidateOpenHypothesisChanged(
                UUID.randomUUID(),
                candidateId,
                changed.bindingId(),
                changed.propositionId(),
                CandidateOpenHypothesisChanged.Status.valueOf(status),
                changed.source(),
                changed.target(),
                changed.bindingFingerprint(),
                changed.bindingVersion(),
                CandidateOpenHypothesisChanged.EXPLICIT_PROPOSITION,
                changed.correlationId(),
                changed.causationId(),
                changed.occurredAt(),
                CandidateOpenHypothesisChanged.CURRENT_SCHEMA_VERSION);
        jdbc.sql("""
                INSERT INTO outbox_events(
                    event_id,aggregate_type,aggregate_id,aggregate_version,event_type,topic,partition_key,
                    correlation_id,causation_id,schema_version,payload,status,attempt_count,available_at,created_at)
                VALUES (:message,'CAUSAL_OPEN_CANDIDATE',:candidate,:version,:eventType,:topic,:partition,
                    :correlation,:causation,:schema,CAST(:payload AS JSONB),'PENDING',0,:at,:at)
                """)
                .param("message", event.messageId())
                .param("candidate", candidateId)
                .param("version", event.lifecycleVersion())
                .param("eventType", CandidateOpenHypothesisChanged.EVENT_TYPE)
                .param("topic", CandidateOpenHypothesisChanged.TOPIC)
                .param("partition", candidateId.toString())
                .param("correlation", event.correlationId())
                .param("causation", event.causationId())
                .param("schema", event.schemaVersion())
                .param("payload", json.writeValueAsString(event))
                .param("at", event.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    private static UUID candidateId(UUID bindingId) {
        return UUID.nameUUIDFromBytes(("causal-open-candidate-v1|" + bindingId).getBytes(StandardCharsets.UTF_8));
    }

    private static String uuidArray(List<UUID> values) {
        return values.stream()
                .map(UUID::toString)
                .reduce((left, right) -> left + "," + right)
                .map(value -> "{" + value + "}")
                .orElse("{}");
    }
}
