package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.targetsets.CandidateOpenHypothesisChanged;
import dev.vlfors.chainnews.causality.internal.application.port.OpenCandidateIntakeStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.ZoneOffset;

@Repository
class JdbcOpenCandidateIntakeStore implements OpenCandidateIntakeStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    JdbcOpenCandidateIntakeStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional
    public Outcome apply(CandidateOpenHypothesisChanged changed) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('causal-open-intake:' || :id, 0))")
                .param("id", changed.candidateId().toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        if (jdbc.sql("SELECT 1 FROM causal_open_candidate_inbox WHERE message_id=:id")
                .param("id", changed.messageId())
                .query(Integer.class)
                .optional()
                .isPresent()) {
            return Outcome.DUPLICATE;
        }
        var current = jdbc.sql("""
                SELECT lifecycle_version FROM causal_open_candidate_intake WHERE candidate_id=:id
                """)
                .param("id", changed.candidateId())
                .query(Long.class)
                .optional();
        if (current.isPresent() && current.orElseThrow() >= changed.lifecycleVersion()) {
            inbox(changed);
            return Outcome.STALE;
        }
        var state = changed.status() == CandidateOpenHypothesisChanged.Status.ACTIVE
                ? "AWAITING_ENDPOINT_SNAPSHOT"
                : "RETIRED";
        jdbc.sql("""
                INSERT INTO causal_open_candidate_intake(
                    candidate_id,binding_id,proposition_id,status,source_endpoint,target_endpoint,
                    evaluation_fingerprint,lifecycle_version,discovery_channel,processing_state,
                    correlation_id,causation_id,updated_at)
                VALUES (:candidate,:binding,:proposition,:status,CAST(:source AS JSONB),CAST(:target AS JSONB),
                    :fingerprint,:version,:channel,:state,:correlation,:causation,:at)
                ON CONFLICT (candidate_id) DO UPDATE SET binding_id=EXCLUDED.binding_id,
                    proposition_id=EXCLUDED.proposition_id,status=EXCLUDED.status,
                    source_endpoint=EXCLUDED.source_endpoint,target_endpoint=EXCLUDED.target_endpoint,
                    evaluation_fingerprint=EXCLUDED.evaluation_fingerprint,
                    lifecycle_version=EXCLUDED.lifecycle_version,discovery_channel=EXCLUDED.discovery_channel,
                    processing_state=EXCLUDED.processing_state,correlation_id=EXCLUDED.correlation_id,
                    causation_id=EXCLUDED.causation_id,updated_at=EXCLUDED.updated_at,
                    hypothesis_id=NULL,attempt_count=0,available_at=EXCLUDED.updated_at,
                    claimed_until=NULL,last_error_code=NULL,completed_at=NULL
                """)
                .param("candidate", changed.candidateId())
                .param("binding", changed.bindingId())
                .param("proposition", changed.propositionId())
                .param("status", changed.status().name())
                .param("source", json.writeValueAsString(changed.source()))
                .param("target", json.writeValueAsString(changed.target()))
                .param("fingerprint", changed.evaluationFingerprint())
                .param("version", changed.lifecycleVersion())
                .param("channel", changed.discoveryChannel())
                .param("state", state)
                .param("correlation", changed.correlationId())
                .param("causation", changed.causationId())
                .param("at", changed.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
        inbox(changed);
        return Outcome.APPLIED;
    }

    private void inbox(CandidateOpenHypothesisChanged changed) {
        jdbc.sql("""
                INSERT INTO causal_open_candidate_inbox(message_id,candidate_id,lifecycle_version,received_at)
                VALUES (:message,:candidate,:version,:at)
                """)
                .param("message", changed.messageId())
                .param("candidate", changed.candidateId())
                .param("version", changed.lifecycleVersion())
                .param("at", changed.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
    }
}
