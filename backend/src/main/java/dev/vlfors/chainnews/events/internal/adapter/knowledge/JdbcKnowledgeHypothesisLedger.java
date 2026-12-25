package dev.vlfors.chainnews.events.internal.adapter.knowledge;

import dev.vlfors.chainnews.events.knowledgehypotheses.KnowledgeHypothesis;
import dev.vlfors.chainnews.events.knowledgehypotheses.KnowledgeHypothesisChanged;
import dev.vlfors.chainnews.events.internal.application.port.KnowledgeHypothesisLedger;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

@Repository
@ConditionalOnProperty(prefix = "chainnews.events", name = "knowledge-hypotheses-enabled", havingValue = "true")
public class JdbcKnowledgeHypothesisLedger implements KnowledgeHypothesisLedger {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcKnowledgeHypothesisLedger(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional
    public AppendOutcome append(KnowledgeHypothesis hypothesis, UUID correlationId, UUID causationId) {
        return appendLocked(hypothesis, correlationId, causationId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<KnowledgeHypothesis> find(UUID hypothesisId) {
        return readCurrent(hypothesisId);
    }

    @Override
    @Transactional
    public Optional<Claim> claim(Instant now, Duration lease) {
        if (lease.isNegative() || lease.isZero()) throw new IllegalArgumentException("lease must be positive");
        var selected = jdbc.sql("""
                SELECT work.hypothesis_id,work.attempt_count
                FROM knowledge_hypothesis_work work
                JOIN knowledge_hypotheses current ON current.hypothesis_id=work.hypothesis_id
                WHERE current.status='QUEUED' AND current.hypothesis_version=work.hypothesis_version
                  AND work.available_at<=:now AND (work.locked_until IS NULL OR work.locked_until<=:now)
                ORDER BY work.available_at,work.hypothesis_id
                FOR UPDATE OF work SKIP LOCKED LIMIT 1
                """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query((row, number) ->
                        new Selected(row.getObject("hypothesis_id", UUID.class), row.getInt("attempt_count")))
                .optional();
        if (selected.isEmpty()) return Optional.empty();
        var value = selected.orElseThrow();
        var token = UUID.randomUUID();
        jdbc.sql("""
                UPDATE knowledge_hypothesis_work SET lock_token=:token,locked_until=:until
                WHERE hypothesis_id=:id
                """)
                .param("token", token)
                .param("until", now.plus(lease).atOffset(ZoneOffset.UTC))
                .param("id", value.hypothesisId())
                .update();
        return Optional.of(new Claim(readCurrent(value.hypothesisId()).orElseThrow(), token, value.attemptCount()));
    }

    @Override
    @Transactional
    public AppendOutcome resolve(
            Claim claim,
            KnowledgeHypothesis.Status outcome,
            KnowledgeHypothesis.Verification provenance,
            Instant at,
            UUID correlationId) {
        assertClaim(claim);
        var resolved = claim.hypothesis().resolve(outcome, provenance, at);
        var result = appendLocked(
                resolved,
                correlationId,
                eventId(resolved.hypothesisId(), claim.hypothesis().version()));
        if (result == AppendOutcome.APPLIED) {
            jdbc.sql("DELETE FROM knowledge_hypothesis_work WHERE hypothesis_id=:id AND lock_token=:token")
                    .param("id", resolved.hypothesisId())
                    .param("token", claim.token())
                    .update();
        }
        return result;
    }

    @Override
    @Transactional
    public void retry(Claim claim, String errorCode, Instant availableAt) {
        if (errorCode == null || errorCode.isBlank()) throw new IllegalArgumentException("errorCode must not be blank");
        var updated = jdbc.sql("""
                UPDATE knowledge_hypothesis_work
                SET attempt_count=attempt_count+1,available_at=:availableAt,last_error_code=:error,
                    lock_token=NULL,locked_until=NULL
                WHERE hypothesis_id=:id AND hypothesis_version=:version AND lock_token=:token
                """)
                .param("availableAt", availableAt.atOffset(ZoneOffset.UTC))
                .param("error", errorCode.strip())
                .param("id", claim.hypothesis().hypothesisId())
                .param("version", claim.hypothesis().version())
                .param("token", claim.token())
                .update();
        if (updated != 1) throw new IllegalStateException("knowledge verification claim is stale");
    }

    private AppendOutcome appendLocked(KnowledgeHypothesis value, UUID correlationId, UUID causationId) {
        if (correlationId == null) throw new IllegalArgumentException("correlationId must not be null");
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('knowledge-hypothesis:' || :id, 0))")
                .param("id", value.hypothesisId().toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        var current = readCurrent(value.hypothesisId());
        if (current.isPresent()) {
            var old = current.orElseThrow();
            if (old.version() >= value.version()) {
                return old.version() == value.version()
                                && old.status() == value.status()
                                && old.materialFingerprint().equals(value.materialFingerprint())
                        ? AppendOutcome.UNCHANGED
                        : AppendOutcome.STALE;
            }
            if (value.version() != old.version() + 1) throw new IllegalArgumentException("version must be contiguous");
            validateTransition(old, value);
        } else if (value.version() != 1 || value.status() != KnowledgeHypothesis.Status.PROPOSED) {
            throw new IllegalArgumentException("new hypothesis must start at PROPOSED version 1");
        }
        jdbc.sql("""
                INSERT INTO knowledge_hypothesis_versions(
                    hypothesis_id,hypothesis_version,subject_kind,subject_id,relation_type,status,
                    material_fingerprint,snapshot,recorded_at)
                VALUES (:id,:version,:subjectKind,:subjectId,:relationType,:status,:fingerprint,
                    CAST(:snapshot AS JSONB),:recordedAt)
                """)
                .param("id", value.hypothesisId())
                .param("version", value.version())
                .param("subjectKind", value.subjectKind().name())
                .param("subjectId", value.subjectId())
                .param("relationType", value.relationType().name())
                .param("status", value.status().name())
                .param("fingerprint", value.materialFingerprint())
                .param("snapshot", json.writeValueAsString(value))
                .param("recordedAt", value.recordedAt().atOffset(ZoneOffset.UTC))
                .update();
        jdbc.sql("""
                INSERT INTO knowledge_hypotheses(
                    hypothesis_id,hypothesis_version,subject_kind,subject_id,relation_type,status,
                    material_fingerprint,updated_at)
                VALUES (:id,:version,:subjectKind,:subjectId,:relationType,:status,:fingerprint,:updatedAt)
                ON CONFLICT (hypothesis_id) DO UPDATE SET
                    hypothesis_version=EXCLUDED.hypothesis_version,subject_kind=EXCLUDED.subject_kind,
                    subject_id=EXCLUDED.subject_id,relation_type=EXCLUDED.relation_type,status=EXCLUDED.status,
                    material_fingerprint=EXCLUDED.material_fingerprint,updated_at=EXCLUDED.updated_at
                """)
                .param("id", value.hypothesisId())
                .param("version", value.version())
                .param("subjectKind", value.subjectKind().name())
                .param("subjectId", value.subjectId())
                .param("relationType", value.relationType().name())
                .param("status", value.status().name())
                .param("fingerprint", value.materialFingerprint())
                .param("updatedAt", value.recordedAt().atOffset(ZoneOffset.UTC))
                .update();
        updateWork(value);
        publish(value, correlationId, causationId);
        return AppendOutcome.APPLIED;
    }

    private void updateWork(KnowledgeHypothesis value) {
        if (value.status() == KnowledgeHypothesis.Status.QUEUED) {
            jdbc.sql("""
                    INSERT INTO knowledge_hypothesis_work(
                        hypothesis_id,hypothesis_version,attempt_count,available_at)
                    VALUES (:id,:version,0,:availableAt)
                    ON CONFLICT (hypothesis_id) DO UPDATE SET hypothesis_version=EXCLUDED.hypothesis_version,
                        attempt_count=0,available_at=EXCLUDED.available_at,lock_token=NULL,locked_until=NULL,
                        last_error_code=NULL
                    """)
                    .param("id", value.hypothesisId())
                    .param("version", value.version())
                    .param("availableAt", value.recordedAt().atOffset(ZoneOffset.UTC))
                    .update();
        } else if (value.status().terminal()) {
            jdbc.sql("DELETE FROM knowledge_hypothesis_work WHERE hypothesis_id=:id")
                    .param("id", value.hypothesisId())
                    .update();
        }
    }

    private void publish(KnowledgeHypothesis value, UUID correlationId, UUID causationId) {
        var messageId = eventId(value.hypothesisId(), value.version());
        var event = new KnowledgeHypothesisChanged(
                messageId,
                value.hypothesisId(),
                value.version(),
                value.subjectKind(),
                value.subjectId(),
                value.relationType(),
                value.status(),
                value.materialFingerprint(),
                correlationId,
                causationId,
                value.recordedAt(),
                1);
        jdbc.sql("""
                INSERT INTO outbox_events(
                    event_id,aggregate_type,aggregate_id,aggregate_version,event_type,topic,partition_key,
                    correlation_id,causation_id,schema_version,payload,status,attempt_count,available_at,created_at)
                VALUES (:messageId,'KNOWLEDGE_HYPOTHESIS',:id,:version,:eventType,:topic,:partitionKey,
                    :correlationId,:causationId,1,CAST(:payload AS JSONB),'PENDING',0,:at,:at)
                ON CONFLICT (aggregate_type,aggregate_id,event_type,aggregate_version) DO NOTHING
                """)
                .param("messageId", messageId)
                .param("id", value.hypothesisId())
                .param("version", value.version())
                .param("eventType", KnowledgeHypothesisChanged.EVENT_TYPE)
                .param("topic", KnowledgeHypothesisChanged.TOPIC)
                .param("partitionKey", value.subjectId().toString())
                .param("correlationId", correlationId)
                .param("causationId", causationId, Types.OTHER)
                .param("payload", json.writeValueAsString(event))
                .param("at", value.recordedAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    private Optional<KnowledgeHypothesis> readCurrent(UUID id) {
        return jdbc.sql("""
                SELECT history.snapshot::text FROM knowledge_hypotheses current
                JOIN knowledge_hypothesis_versions history
                  ON history.hypothesis_id=current.hypothesis_id
                 AND history.hypothesis_version=current.hypothesis_version
                WHERE current.hypothesis_id=:id
                """)
                .param("id", id)
                .query(String.class)
                .optional()
                .map(value -> json.readValue(value, KnowledgeHypothesis.class));
    }

    private void assertClaim(Claim claim) {
        var count = jdbc.sql("""
                SELECT count(*) FROM knowledge_hypothesis_work
                WHERE hypothesis_id=:id AND hypothesis_version=:version AND lock_token=:token
                """)
                .param("id", claim.hypothesis().hypothesisId())
                .param("version", claim.hypothesis().version())
                .param("token", claim.token())
                .query(Long.class)
                .single();
        if (count != 1) throw new IllegalStateException("knowledge verification claim is stale");
    }

    private static void validateTransition(KnowledgeHypothesis old, KnowledgeHypothesis next) {
        if (old.subjectKind() != next.subjectKind()
                || !old.subjectId().equals(next.subjectId())
                || old.relationType() != next.relationType()) {
            throw new IllegalArgumentException("knowledge hypothesis identity cannot change");
        }
        var valid = old.status() == KnowledgeHypothesis.Status.PROPOSED
                        && next.status() == KnowledgeHypothesis.Status.QUEUED
                || old.status() == KnowledgeHypothesis.Status.QUEUED
                        && next.status().terminal()
                || old.status().terminal() && next.status() == KnowledgeHypothesis.Status.PROPOSED;
        if (!valid) throw new IllegalArgumentException("invalid knowledge hypothesis transition");
        if (old.status().terminal() && old.materialFingerprint().equals(next.materialFingerprint())) {
            throw new IllegalArgumentException("correction must change proposal material");
        }
        if (!old.status().terminal() && !old.materialFingerprint().equals(next.materialFingerprint())) {
            throw new IllegalArgumentException("proposal material changed during verification");
        }
    }

    private static UUID eventId(UUID hypothesisId, long version) {
        return UUID.nameUUIDFromBytes(
                ("knowledge-hypothesis:" + hypothesisId + ":" + version).getBytes(StandardCharsets.UTF_8));
    }

    private record Selected(UUID hypothesisId, int attemptCount) {}
}
