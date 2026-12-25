package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.analysisresults.CausalAssessmentReusePolicy;
import dev.vlfors.chainnews.causality.analysisresults.CausalEndpointSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisLedger;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.OpenHypothesisInvalidated;
import dev.vlfors.chainnews.causality.internal.application.analysis.PairAdmission;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcCausalHypothesisLedger implements CausalHypothesisLedger {
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final Duration extractedClaimSettleDelay;

    JdbcCausalHypothesisLedger(
            JdbcClient jdbc,
            ObjectMapper json,
            @Value("${chainnews.causality.extracted-claim-settle-delay:PT2S}") Duration extractedClaimSettleDelay) {
        this.jdbc = jdbc;
        this.json = json;
        if (extractedClaimSettleDelay.isNegative()) {
            throw new IllegalArgumentException("extracted claim settle delay must not be negative");
        }
        this.extractedClaimSettleDelay = extractedClaimSettleDelay;
    }

    @Override
    @Transactional
    public Registration register(CausalHypothesisSnapshot snapshot, Instant registeredAt) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('open-hypothesis:' || :id, 0))")
                .param("id", snapshot.hypothesisId().toString())
                .query((row, n) -> Boolean.TRUE)
                .single();
        var current = current(snapshot.hypothesisId());
        var storedVersion = jdbc.sql("""
                SELECT snapshot::text FROM causal_open_hypothesis_versions
                WHERE hypothesis_id=:id AND hypothesis_version=:version
                """)
                .param("id", snapshot.hypothesisId())
                .param("version", snapshot.hypothesisVersion())
                .query(String.class)
                .optional();
        if (storedVersion.isPresent()) {
            var stored = json.readValue(storedVersion.orElseThrow(), CausalHypothesisSnapshot.class);
            if (!stored.equals(snapshot))
                throw new IllegalArgumentException("same hypothesis version has another payload");
            appendProvenance(snapshot, registeredAt);
            return result(Outcome.DUPLICATE, snapshot);
        }
        if (current.isPresent()
                && snapshot.hypothesisVersion() <= current.orElseThrow().hypothesisVersion()) {
            throw new IllegalArgumentException("hypothesis version must be monotonic");
        }
        var outcome = registrationOutcome(current, snapshot);
        storeEndpoint(snapshot.source(), registeredAt);
        storeEndpoint(snapshot.target(), registeredAt);
        jdbc.sql("""
                INSERT INTO causal_open_hypothesis_versions (
                    hypothesis_id, hypothesis_version, material_fingerprint, source_endpoint_snapshot_fingerprint,
                    target_endpoint_snapshot_fingerprint, proposition_fingerprint, initial_origin, snapshot, registered_at)
                VALUES (:id,:version,:material,:source,:target,:proposition,:origin,CAST(:snapshot AS JSONB),:at)
                """)
                .param("id", snapshot.hypothesisId())
                .param("version", snapshot.hypothesisVersion())
                .param("material", snapshot.materialFingerprint())
                .param("source", snapshot.source().snapshotFingerprint())
                .param("target", snapshot.target().snapshotFingerprint())
                .param("proposition", snapshot.proposition().materialFingerprint())
                .param("origin", snapshot.initialOrigin())
                .param("snapshot", json.writeValueAsString(snapshot))
                .param("at", OffsetDateTime.ofInstant(registeredAt, ZoneOffset.UTC))
                .update();
        jdbc.sql("""
                INSERT INTO causal_open_hypothesis_current(hypothesis_id,hypothesis_version,material_fingerprint,updated_at)
                VALUES (:id,:version,:material,:at)
                ON CONFLICT (hypothesis_id) DO UPDATE SET hypothesis_version=EXCLUDED.hypothesis_version,
                    material_fingerprint=EXCLUDED.material_fingerprint, updated_at=EXCLUDED.updated_at
                """)
                .param("id", snapshot.hypothesisId())
                .param("version", snapshot.hypothesisVersion())
                .param("material", snapshot.materialFingerprint())
                .param("at", OffsetDateTime.ofInstant(registeredAt, ZoneOffset.UTC))
                .update();
        appendProvenance(snapshot, registeredAt);
        if (outcome == Outcome.REGISTERED_REUSE && analysisReady(snapshot)) {
            promoteReusableWork(snapshot, registeredAt);
        }
        enqueue(current, outcome, snapshot, registeredAt);
        invalidatePublishedPair(current, outcome, snapshot, registeredAt);
        return result(outcome, snapshot);
    }

    @Override
    public Optional<CausalHypothesisSnapshot> current(UUID hypothesisId) {
        return jdbc.sql("""
                SELECT version.snapshot::text FROM causal_open_hypothesis_current current
                JOIN causal_open_hypothesis_versions version
                  ON version.hypothesis_id=current.hypothesis_id
                 AND version.hypothesis_version=current.hypothesis_version
                WHERE current.hypothesis_id=:id
                """)
                .param("id", hypothesisId)
                .query(String.class)
                .optional()
                .map(value -> json.readValue(value, CausalHypothesisSnapshot.class));
    }

    private void storeEndpoint(CausalEndpointSnapshot endpoint, Instant at) {
        jdbc.sql("""
                INSERT INTO causal_endpoint_snapshots(snapshot_fingerprint,material_fingerprint,endpoint_id,
                    endpoint_kind,event_id,snapshot,created_at)
                VALUES (:snapshotFingerprint,:material,:id,:kind,:event,CAST(:snapshot AS JSONB),:at)
                ON CONFLICT (snapshot_fingerprint) DO NOTHING
                """)
                .param("snapshotFingerprint", endpoint.snapshotFingerprint())
                .param("material", endpoint.materialFingerprint())
                .param("id", endpoint.endpointId())
                .param("kind", endpoint.kind().name())
                .param("event", endpoint.eventId(), Types.OTHER)
                .param("snapshot", json.writeValueAsString(endpoint))
                .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                .update();
    }

    private void appendProvenance(CausalHypothesisSnapshot snapshot, Instant at) {
        var timestamp = OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
        snapshot.discoveryChannels()
                .forEach(channel -> jdbc.sql("""
                INSERT INTO causal_open_hypothesis_channels(hypothesis_id,channel,first_seen_at)
                VALUES (:id,:value,:at) ON CONFLICT DO NOTHING
                """)
                        .param("id", snapshot.hypothesisId())
                        .param("value", channel)
                        .param("at", timestamp)
                        .update());
        snapshot.sourceClaimIds()
                .forEach(claim -> jdbc.sql("""
                INSERT INTO causal_open_hypothesis_claims(hypothesis_id,claim_id,first_seen_at)
                VALUES (:id,:value,:at) ON CONFLICT DO NOTHING
                """)
                        .param("id", snapshot.hypothesisId())
                        .param("value", claim)
                        .param("at", timestamp)
                        .update());
    }

    /**
     * Technical endpoint promotion keeps the paid-work key, but the worker must consume the current snapshot.
     * READY work and work claimed before provider dispatch can safely move to the latest technical snapshot.
     * The short quiet period lets endpoint reassignment events coalesce before paid analysis starts.
     */
    private void promoteReusableWork(CausalHypothesisSnapshot snapshot, Instant at) {
        jdbc.sql("""
                UPDATE causal_open_hypothesis_work
                SET hypothesis_version=:version, registered_at=:at, available_at=:available,
                    status='READY', claimed_until=NULL, claim_token=NULL, last_error_code=NULL
                WHERE hypothesis_id=:id AND action='ANALYZE' AND paid_work_key=:paidWorkKey
                  AND (status='READY' OR (status='CLAIMED' AND provider_dispatched_at IS NULL))
                """)
                .param("id", snapshot.hypothesisId())
                .param("version", snapshot.hypothesisVersion())
                .param("paidWorkKey", snapshot.paidWorkKey())
                .param("available", availableAt(snapshot, at))
                .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                .update();
    }

    private void enqueue(
            Optional<CausalHypothesisSnapshot> previous,
            Outcome outcome,
            CausalHypothesisSnapshot snapshot,
            Instant at) {
        var action = switch (outcome) {
            case REGISTERED_NEW, REGISTERED_REPLAY -> analysisReady(snapshot) ? "ANALYZE" : null;
            case RECONCILE_SELF_PAIR -> "RECONCILE";
            case REGISTERED_REUSE ->
                analysisReady(snapshot)
                                && previous.filter(JdbcCausalHypothesisLedger::analysisReady)
                                        .isEmpty()
                        ? "ANALYZE"
                        : null;
            case DUPLICATE -> null;
        };
        if (action == null) return;
        jdbc.sql("""
                INSERT INTO causal_open_hypothesis_work(
                    hypothesis_id,hypothesis_version,action,paid_work_key,status,available_at,registered_at)
                VALUES (:id,:version,:action,:paidWorkKey,'READY',:available,:at)
                ON CONFLICT DO NOTHING
                """)
                .param("id", snapshot.hypothesisId())
                .param("version", snapshot.hypothesisVersion())
                .param("action", action)
                .param("paidWorkKey", snapshot.paidWorkKey())
                .param("available", availableAt(snapshot, at))
                .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                .update();
    }

    private OffsetDateTime availableAt(CausalHypothesisSnapshot snapshot, Instant at) {
        var delay = snapshot.sourceClaimIds().isEmpty() ? Duration.ZERO : extractedClaimSettleDelay;
        return OffsetDateTime.ofInstant(at.plus(delay), ZoneOffset.UTC);
    }

    /** A nomination without a pair signal must not reserve the shared paid-work key. */
    private static boolean analysisReady(CausalHypothesisSnapshot snapshot) {
        return snapshot.source().kind() == CausalEndpointSnapshot.Kind.EVENT
                && snapshot.target().kind() == CausalEndpointSnapshot.Kind.EVENT
                && PairAdmission.hasOpenPairSignal(snapshot);
    }

    private void invalidatePublishedPair(
            Optional<CausalHypothesisSnapshot> previous,
            Outcome outcome,
            CausalHypothesisSnapshot current,
            Instant at) {
        if (previous.isEmpty() || (outcome != Outcome.REGISTERED_REPLAY && outcome != Outcome.RECONCILE_SELF_PAIR))
            return;
        var old = previous.orElseThrow();
        var sourceEventId = old.source().eventId();
        var targetEventId = old.target().eventId();
        if (sourceEventId == null || targetEventId == null || sourceEventId.equals(targetEventId)) return;
        var messageId = UUID.randomUUID();
        var event = new OpenHypothesisInvalidated(
                messageId,
                current.hypothesisId(),
                old.hypothesisVersion(),
                sourceEventId,
                targetEventId,
                outcome == Outcome.RECONCILE_SELF_PAIR
                        ? OpenHypothesisInvalidated.Reason.SELF_PAIR_COLLAPSED
                        : OpenHypothesisInvalidated.Reason.MATERIAL_REBOUND,
                current.hypothesisId(),
                current.hypothesisId(),
                at,
                OpenHypothesisInvalidated.CURRENT_SCHEMA_VERSION);
        jdbc.sql("""
                INSERT INTO outbox_events(
                    event_id,aggregate_type,aggregate_id,aggregate_version,event_type,topic,partition_key,
                    correlation_id,causation_id,schema_version,payload,status,attempt_count,available_at,created_at)
                VALUES (:message,'CAUSAL_OPEN_HYPOTHESIS',:hypothesis,:version,:eventType,:topic,:partition,
                    :correlation,:causation,:schema,CAST(:payload AS JSONB),'PENDING',0,:at,:at)
                """)
                .param("message", messageId)
                .param("hypothesis", current.hypothesisId())
                .param("version", current.hypothesisVersion())
                .param("eventType", OpenHypothesisInvalidated.EVENT_TYPE)
                .param("topic", OpenHypothesisInvalidated.TOPIC)
                .param("partition", current.hypothesisId().toString())
                .param("correlation", event.correlationId())
                .param("causation", event.causationId())
                .param("schema", event.schemaVersion())
                .param("payload", json.writeValueAsString(event))
                .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                .update();
    }

    private static Outcome registrationOutcome(
            Optional<CausalHypothesisSnapshot> current, CausalHypothesisSnapshot snapshot) {
        if (snapshot.selfCollapsed()) return Outcome.RECONCILE_SELF_PAIR;
        if (current.isEmpty()) return Outcome.REGISTERED_NEW;
        return CausalAssessmentReusePolicy.decide(current.orElseThrow(), snapshot)
                        == CausalAssessmentReusePolicy.Decision.REPLAY
                ? Outcome.REGISTERED_REPLAY
                : Outcome.REGISTERED_REUSE;
    }

    private static Registration result(Outcome outcome, CausalHypothesisSnapshot snapshot) {
        return new Registration(outcome, snapshot.hypothesisId(), snapshot.hypothesisVersion(), snapshot.paidWorkKey());
    }
}
