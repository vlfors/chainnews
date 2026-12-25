package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.adapter.configuration.CandidateSearchProperties;
import dev.vlfors.chainnews.candidates.internal.application.generation.ImpactOntology;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateEventFactsStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateRankingPolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateTypePolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CommonEntityPolicy;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEntityRole;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;
import dev.vlfors.chainnews.events.candidatefacts.TemporalEvidence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcCandidateEventFactsStore implements CandidateEventFactsStore {
    private static final Logger log = LoggerFactory.getLogger(JdbcCandidateEventFactsStore.class);
    private static final int IMPACT_PAGE = 250;
    private static final int IMPACT_DEBOUNCE_BASE_SECONDS = 2;
    private static final int IMPACT_DEBOUNCE_MAX_EXTRA_SECONDS = 30;
    private static final int IMPACT_JOBS_PER_DELAY_SECOND = 5;

    private final JdbcClient jdbc;
    private final CandidateTypePolicy typePolicy;
    private final CandidateSearchTelemetry telemetry;
    private final long windowSeconds;
    private final long ongoingSeconds;

    private final CommonEntityPolicy entityPolicy;
    private final boolean provisionalAnchors;
    private final boolean impactSignatures;

    JdbcCandidateEventFactsStore(
            JdbcClient jdbc,
            CandidateTypePolicy typePolicy,
            CandidateSearchProperties properties,
            CandidateSearchTelemetry telemetry,
            CommonEntityPolicy entityPolicy) {
        this.jdbc = jdbc;
        this.typePolicy = typePolicy;
        this.telemetry = telemetry;
        this.windowSeconds = properties.window().toSeconds();
        this.ongoingSeconds = properties.maxOngoingSourceAge().toSeconds();
        this.entityPolicy = entityPolicy;
        this.provisionalAnchors = properties.provisionalAnchorsEnabled();
        this.impactSignatures = properties.impactExposureEnabled();
    }

    /**
     * Online v2 and the bootstrap export may apply facts of one Event concurrently. The
     * Event-scoped transaction lock serializes them, so the old facts read here are the
     * committed latest ones and an older version can never overwrite a newer projection.
     */
    @Override
    @Transactional
    public ProjectionOutcome apply(UUID messageId, CandidateEventFacts facts) {
        lockEvent(facts.eventId());
        var duplicate = jdbc.sql("SELECT 1 FROM candidate_message_inbox WHERE message_id = :id")
                .param("id", messageId)
                .query(Integer.class)
                .optional()
                .isPresent();
        if (duplicate) {
            telemetry.duplicateMessage();
            recordProjection(ProjectionOutcome.DUPLICATE, facts, 0);
            return ProjectionOutcome.DUPLICATE;
        }

        var old = find(facts.eventId());
        if (old.isPresent() && facts.eventFactsVersion() < old.orElseThrow().eventFactsVersion()) {
            saveInbox(messageId, facts);
            recordProjection(ProjectionOutcome.STALE, facts, 0);
            return ProjectionOutcome.STALE;
        }
        if (old.isPresent() && facts.eventFactsVersion() == old.orElseThrow().eventFactsVersion()) {
            if (!facts.fingerprint().equals(old.orElseThrow().fingerprint())) {
                throw new CandidateFactsContractException(
                        "same eventFactsVersion has different facts: " + facts.eventId());
            }
            updateAuditVersions(facts);
            saveInbox(messageId, facts);
            recordProjection(ProjectionOutcome.AUDIT_ONLY, facts, 0);
            return ProjectionOutcome.AUDIT_ONLY;
        }

        var impacted = new LinkedHashSet<UUID>();
        impacted.add(facts.eventId());
        old.ifPresent(value -> impacted.addAll(findPotentialTargets(value)));
        impacted.addAll(findPotentialTargets(facts));
        impacted.addAll(claimedEffects(facts.eventId()));
        saveProjection(facts);
        if (impactSignatures) enqueueSignatures(facts);
        for (var targetId : impacted) markDirty(targetId);
        saveInbox(messageId, facts);
        telemetry.impactedTargets(impacted.size());
        recordProjection(ProjectionOutcome.APPLIED, facts, impacted.size());
        return ProjectionOutcome.APPLIED;
    }

    private void lockEvent(UUID eventId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('candidate-event-facts:' || :eventId, 0))")
                .param("eventId", eventId.toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
    }

    @Override
    public Optional<CandidateEventFacts> find(UUID eventId) {
        return jdbc.sql("""
                        SELECT event_id, event_facts_version, membership_version,
                               snapshot_version, facts_fingerprint, canonical_type,
                               raw_type_label, classification_state, classification_version,
                               time_start, time_end_exclusive, time_granularity,
                               lifecycle_status, consistency_status, identity_status, time_basis,
                               temporal_kind, temporal_contract_version, temporal_provenance,
                               relative_order, observation_time
                        FROM candidate_event_facts WHERE event_id = :eventId
                        """)
                .param("eventId", eventId)
                .query((row, number) -> new CandidateEventFacts(
                        row.getObject("event_id", UUID.class),
                        row.getLong("event_facts_version"),
                        row.getLong("membership_version"),
                        row.getLong("snapshot_version"),
                        candidateType(row.getString("canonical_type")),
                        instant(row.getObject("time_start", OffsetDateTime.class)),
                        instant(row.getObject("time_end_exclusive", OffsetDateTime.class)),
                        CandidateEventFacts.TimeGranularity.valueOf(row.getString("time_granularity")),
                        CandidateEventFacts.LifecycleStatus.valueOf(row.getString("lifecycle_status")),
                        CandidateEventFacts.ConsistencyStatus.valueOf(row.getString("consistency_status")),
                        CandidateEventFacts.IdentityStatus.valueOf(row.getString("identity_status")),
                        findEntities(eventId),
                        new Fingerprint(row.getString("facts_fingerprint").strip()),
                        CandidateEventFacts.TimeBasis.valueOf(row.getString("time_basis")),
                        temporal(row),
                        row.getString("raw_type_label"),
                        row.getString("classification_state"),
                        row.getLong("classification_version")))
                .optional();
    }

    private List<CandidateEventFacts.EntityFact> findEntities(UUID eventId) {
        return jdbc.sql("""
                        SELECT entity_id, entity_policy_key, entity_key_version, entity_role, provisional,
                               anchor_group_key
                        FROM candidate_event_entities WHERE event_id = :eventId
                        ORDER BY entity_id, entity_role
                        """)
                .param("eventId", eventId)
                .query((row, number) -> new CandidateEventFacts.EntityFact(
                        row.getObject("entity_id", UUID.class),
                                row.getString("entity_policy_key").strip(),
                        row.getInt("entity_key_version"),
                                row.getString("entity_role").strip(),
                        row.getBoolean("provisional"), row.getString("anchor_group_key")))
                .list();
    }

    /** Targets an article claims this Event caused; they are re-searched whatever the entity overlap. */
    private List<UUID> claimedEffects(UUID causeEventId) {
        return jdbc.sql("""
                SELECT link.effect_event_id
                FROM candidate_claim_links link
                JOIN candidate_event_facts target ON target.event_id = link.effect_event_id
                WHERE link.cause_event_id = :causeId AND link.status = 'ACTIVE'
                UNION
                SELECT link.effect_event_id
                FROM candidate_proposition_links link
                JOIN candidate_event_facts target ON target.event_id = link.effect_event_id
                WHERE link.cause_event_id = :causeId AND link.status = 'ACTIVE'
                ORDER BY effect_event_id
                """).param("causeId", causeEventId).query(UUID.class).list();
    }

    /** Placeholder for an empty IN list: never an entity id. */
    private static final UUID NO_ID = new UUID(0, 0);

    private List<UUID> findPotentialTargets(CandidateEventFacts source) {
        if (source.timeStart() == null) return source.unknownTimeEvidence() ? coAnchoredTargets(source) : List.of();
        if (source.lifecycleStatus() != CandidateEventFacts.LifecycleStatus.OCCURRED
                && source.lifecycleStatus() != CandidateEventFacts.LifecycleStatus.ONGOING) return List.of();
        if (source.lifecycleStatus() == CandidateEventFacts.LifecycleStatus.OCCURRED
                && source.timeEndExclusive() == null) {
            return List.of();
        }
        var entityIds = source.entities().stream()
                .filter(it -> !it.provisional() && it.recognized())
                .map(CandidateEventFacts.EntityFact::entityId)
                .distinct()
                .toList();
        // REL-31: targets reached through an issuer/fund group; REL-37: through a provisional anchor (flag on).
        var groupKeys = source.entities().stream()
                .filter(it -> !it.provisional() && it.recognized())
                .map(CandidateEventFacts.EntityFact::anchorGroupKey)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        var provisionalIds = provisionalAnchors
                ? source.entities().stream()
                        .filter(entityPolicy::anchorableProvisional)
                        .map(CandidateEventFacts.EntityFact::entityId)
                        .distinct()
                        .toList()
                : List.<UUID>of();
        if (entityIds.isEmpty() && groupKeys.isEmpty() && provisionalIds.isEmpty()) return List.of();
        var found = new ArrayList<UUID>();
        UUID cursor = null;
        while (true) {
            var page = impactPage(source, entityIds, groupKeys, provisionalIds, cursor);
            if (page.isEmpty()) break;
            found.addAll(page);
            if (page.size() < IMPACT_PAGE) break;
            cursor = page.get(page.size() - 1);
        }
        return found;
    }

    private List<UUID> impactPage(
            CandidateEventFacts source,
            List<UUID> entityIds,
            List<String> groupKeys,
            List<UUID> provisionalIds,
            UUID cursor) {
        var cursorClause = cursor == null ? "" : " AND target.event_id > :cursor";
        var query = jdbc.sql("""
                        SELECT DISTINCT target.event_id
                        FROM candidate_event_facts target
                        JOIN candidate_event_entities entity ON entity.event_id = target.event_id
                        WHERE target.event_id <> :sourceId
                          AND target.time_start IS NOT NULL
                          AND target.time_start >= :sourceStart
                          AND ((NOT entity.provisional
                                AND (entity.entity_id IN (:entityIds) OR entity.anchor_group_key IN (:groupKeys)))
                               OR (entity.provisional AND entity.entity_id IN (:provisionalIds)))
                          AND entity.entity_role IN (:allowedRoles)
                          AND (CASE target.canonical_type
                        """ + targetTypeScoreCase(source.eventType()) + """
                               ELSE :unknownTypeScore END) > 0.0
                          AND (
                              (:sourceLifecycle = 'OCCURRED'
                               AND GREATEST(0, EXTRACT(EPOCH FROM (target.time_start - :sourceEnd))) <= :windowSeconds)
                              OR
                              (:sourceLifecycle = 'ONGOING'
                               AND EXTRACT(EPOCH FROM (target.time_start - :sourceStart)) <= :ongoingSeconds)
                          )
                        """ + cursorClause + """
                        ORDER BY target.event_id
                        LIMIT :limit
                        """)
                .param("sourceId", source.eventId())
                .param("sourceStart", source.timeStart().atOffset(ZoneOffset.UTC))
                .param("sourceEnd", offset(source.timeEndExclusive()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("sourceLifecycle", source.lifecycleStatus().name())
                .param("entityIds", entityIds.isEmpty() ? List.of(NO_ID) : entityIds)
                .param("groupKeys", groupKeys.isEmpty() ? List.of("-") : groupKeys)
                .param("provisionalIds", provisionalIds.isEmpty() ? List.of(NO_ID) : provisionalIds)
                .param("allowedRoles", CandidateEntityRole.allowedNames())
                .param("windowSeconds", windowSeconds)
                .param("ongoingSeconds", ongoingSeconds)
                .param("unknownTypeScore", CandidateRankingPolicy.UNKNOWN_TYPE_SCORE)
                .param("limit", IMPACT_PAGE);
        if (cursor != null) query = query.param("cursor", cursor);
        return query.query(UUID.class).list();
    }

    private String targetTypeScoreCase(CandidateEventType source) {
        var result = new StringBuilder();
        for (var target : CandidateEventType.values()) {
            result.append(" WHEN '")
                    .append(target.name())
                    .append("' THEN ")
                    .append(
                            source == null
                                    ? CandidateRankingPolicy.UNKNOWN_TYPE_SCORE
                                    : typePolicy.score(source, target));
        }
        return result.toString();
    }

    private void saveProjection(CandidateEventFacts facts) {
        var written = jdbc.sql("""
                INSERT INTO candidate_event_facts (
                    event_id, event_facts_version, membership_version, snapshot_version,
                    facts_fingerprint, canonical_type, raw_type_label, classification_state,
                    classification_version, time_start, time_end_exclusive,
                    time_granularity, lifecycle_status, consistency_status, identity_status, time_basis,
                    temporal_kind, temporal_contract_version, temporal_provenance, relative_order, observation_time
                ) VALUES (
                    :eventId, :factsVersion, :membershipVersion, :snapshotVersion,
                    :fingerprint, :type, :rawTypeLabel, :classificationState,
                    :classificationVersion, :timeStart, :timeEnd, :granularity,
                    :lifecycle, :consistency, :identity, :timeBasis,
                    :temporalKind, :temporalVersion, :temporalProvenance, :relativeOrder, :observationTime
                ) ON CONFLICT (event_id) DO UPDATE SET
                    event_facts_version = EXCLUDED.event_facts_version,
                    membership_version = EXCLUDED.membership_version,
                    snapshot_version = EXCLUDED.snapshot_version,
                    facts_fingerprint = EXCLUDED.facts_fingerprint,
                    canonical_type = EXCLUDED.canonical_type,
                    raw_type_label = EXCLUDED.raw_type_label,
                    classification_state = EXCLUDED.classification_state,
                    classification_version = EXCLUDED.classification_version,
                    time_start = EXCLUDED.time_start,
                    time_end_exclusive = EXCLUDED.time_end_exclusive,
                    time_granularity = EXCLUDED.time_granularity,
                    lifecycle_status = EXCLUDED.lifecycle_status,
                    consistency_status = EXCLUDED.consistency_status,
                    identity_status = EXCLUDED.identity_status,
                    time_basis = EXCLUDED.time_basis,
                    temporal_kind = EXCLUDED.temporal_kind,
                    temporal_contract_version = EXCLUDED.temporal_contract_version,
                    temporal_provenance = EXCLUDED.temporal_provenance,
                    relative_order = EXCLUDED.relative_order,
                    observation_time = EXCLUDED.observation_time,
                    updated_at = CURRENT_TIMESTAMP
                WHERE candidate_event_facts.event_facts_version < EXCLUDED.event_facts_version
                """)
                .param("eventId", facts.eventId())
                .param("factsVersion", facts.eventFactsVersion())
                .param("membershipVersion", facts.membershipVersion())
                .param("snapshotVersion", facts.snapshotVersion())
                .param("fingerprint", facts.fingerprint().value())
                .param(
                        "type",
                        facts.eventType() == null ? null : facts.eventType().name(),
                        Types.VARCHAR)
                .param("rawTypeLabel", facts.rawTypeLabel())
                .param("classificationState", facts.classificationState())
                .param("classificationVersion", facts.classificationVersion())
                .param("timeStart", offset(facts.timeStart()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("timeEnd", offset(facts.timeEndExclusive()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("granularity", facts.timeGranularity().name())
                .param("lifecycle", facts.lifecycleStatus().name())
                .param("consistency", facts.consistencyStatus().name())
                .param("identity", facts.identityStatus().name())
                .param("timeBasis", facts.timeBasis().name())
                .param(
                        "temporalKind",
                        facts.temporal().contractVersion() >= TemporalEvidence.VERSION
                                ? facts.temporal().kind().name()
                                : null,
                        Types.VARCHAR)
                .param("temporalVersion", facts.temporal().contractVersion())
                .param(
                        "temporalProvenance",
                        facts.temporal().contractVersion() >= TemporalEvidence.VERSION
                                ? facts.temporal().provenance()
                                : null,
                        Types.VARCHAR)
                .param("relativeOrder", facts.temporal().relativeOrder(), Types.VARCHAR)
                .param("observationTime", offset(facts.temporal().observationTime()), Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
        if (written != 1) {
            throw new IllegalStateException("newer candidate facts already projected: " + facts.eventId());
        }
        jdbc.sql("DELETE FROM candidate_event_entities WHERE event_id = :eventId")
                .param("eventId", facts.eventId())
                .update();
        for (var entity : facts.entities()) {
            jdbc.sql("""
                    INSERT INTO candidate_event_entities (
                        event_id, event_facts_version, entity_id, entity_policy_key,
                        entity_key_version, entity_role, provisional, anchor_group_key
                    ) VALUES (:eventId, :factsVersion, :entityId, :policyKey, :keyVersion, :role, :provisional,
                              :anchorGroupKey)
                    """)
                    .param("eventId", facts.eventId())
                    .param("factsVersion", facts.eventFactsVersion())
                    .param("entityId", entity.entityId())
                    .param("policyKey", entity.policyKey())
                    .param("keyVersion", entity.keyVersion())
                    .param("role", entity.roleName())
                    .param("provisional", entity.provisional())
                    .param("anchorGroupKey", entity.anchorGroupKey(), Types.CHAR)
                    .update();
        }
    }

    private void updateAuditVersions(CandidateEventFacts facts) {
        jdbc.sql("""
                UPDATE candidate_event_facts SET
                    membership_version = GREATEST(membership_version, :membershipVersion),
                    snapshot_version = GREATEST(snapshot_version, :snapshotVersion),
                    updated_at = CURRENT_TIMESTAMP
                WHERE event_id = :eventId
                """)
                .param("membershipVersion", facts.membershipVersion())
                .param("snapshotVersion", facts.snapshotVersion())
                .param("eventId", facts.eventId())
                .update();
    }

    private static TemporalEvidence temporal(ResultSet row) throws SQLException {
        var basis = CandidateEventFacts.TimeBasis.valueOf(row.getString("time_basis"));
        var version = row.getInt("temporal_contract_version");
        if (version < TemporalEvidence.VERSION) {
            return TemporalEvidence.legacy(basis.name());
        }
        var observation = row.getObject("observation_time", OffsetDateTime.class);
        return new TemporalEvidence(
                TemporalEvidence.Kind.valueOf(row.getString("temporal_kind")),
                version,
                row.getString("temporal_provenance"),
                row.getString("relative_order"),
                observation == null ? null : observation.toInstant());
    }

    /** Targets that share an anchor with a source that has no stated interval. The window does not apply. */
    private List<UUID> coAnchoredTargets(CandidateEventFacts source) {
        var entityIds = source.entities().stream()
                .filter(it -> !it.provisional() && it.recognized())
                .map(CandidateEventFacts.EntityFact::entityId)
                .distinct()
                .toList();
        if (entityIds.isEmpty()) return List.of();
        return jdbc.sql("""
                SELECT DISTINCT target.event_id
                FROM candidate_event_facts target
                JOIN candidate_event_entities entity ON entity.event_id = target.event_id
                WHERE target.event_id <> :sourceId
                  AND NOT entity.provisional
                  AND entity.entity_id IN (:entityIds)
                  AND entity.entity_role IN (:allowedRoles)
                ORDER BY target.event_id
                LIMIT :limit
                """)
                .param("sourceId", source.eventId())
                .param("entityIds", entityIds)
                .param("allowedRoles", CandidateEntityRole.allowedNames())
                .param("limit", IMPACT_PAGE)
                .query(UUID.class)
                .list();
    }

    private void enqueueSignatures(CandidateEventFacts facts) {
        if (facts.unresolvedClassification()) return;
        for (var role : CausalSignature.Role.values()) {
            jdbc.sql("""
                    INSERT INTO impact_signature_jobs (event_id, role, facts_fingerprint, status, attempt_count, available_at)
                    VALUES (:eventId, :role, :fingerprint, 'PENDING', 0, CURRENT_TIMESTAMP)
                    ON CONFLICT (event_id, role) DO UPDATE SET
                        facts_fingerprint = EXCLUDED.facts_fingerprint, status = 'PENDING',
                        available_at = CURRENT_TIMESTAMP
                    WHERE impact_signature_jobs.facts_fingerprint IS DISTINCT FROM EXCLUDED.facts_fingerprint
                       OR impact_signature_jobs.status IN ('PENDING', 'RETRY')
                    """)
                    .param("eventId", facts.eventId())
                    .param("role", role.name())
                    .param(
                            "fingerprint",
                            ImpactOntology.jobFingerprint(facts.fingerprint().value()))
                    .update();
        }
    }

    private static CandidateEventType candidateType(String value) {
        return value == null ? null : CandidateEventType.valueOf(value);
    }

    private void markDirty(UUID targetId) {
        markDirty(jdbc, targetId);
    }

    /** The target must already have projected facts (candidate_target_state references them). */
    static void markDirty(JdbcClient jdbc, UUID targetId) {
        jdbc.sql("""
                INSERT INTO candidate_target_state (target_event_id, dirty_revision)
                VALUES (:targetId, 1)
                ON CONFLICT (target_event_id) DO UPDATE SET
                    dirty_revision = CASE
                        WHEN candidate_target_state.dirty_revision = candidate_target_state.processed_revision
                            THEN candidate_target_state.dirty_revision + 1
                        WHEN candidate_target_state.claimed_revision IS NOT NULL
                             AND candidate_target_state.dirty_revision = candidate_target_state.claimed_revision
                            THEN candidate_target_state.dirty_revision + 1
                        ELSE candidate_target_state.dirty_revision
                    END,
                    attempt_count = 0,
                    last_error_code = NULL,
                    dirty_not_before = CURRENT_TIMESTAMP,
                    next_attempt_at = CASE WHEN candidate_target_state.claimed_revision IS NULL
                        THEN CURRENT_TIMESTAMP ELSE candidate_target_state.next_attempt_at END,
                    updated_at = CURRENT_TIMESTAMP
                """).param("targetId", targetId).update();
    }

    /**
     * Impact signatures arrive in pages. Debouncing their derived dirty signal processes the
     * latest complete signature snapshot instead of every intermediate page.
     */
    static void markDirtyAfterImpactBatch(JdbcClient jdbc, UUID targetId) {
        jdbc.sql("""
                INSERT INTO candidate_target_state (target_event_id, dirty_revision, dirty_not_before)
                VALUES (:targetId, 1, CURRENT_TIMESTAMP + (
                    :baseSeconds + LEAST(:maxExtraSeconds, CEIL((
                        SELECT count(*) FROM impact_signature_jobs
                        WHERE status IN ('PENDING', 'RETRY')
                    ) / CAST(:jobsPerDelaySecond AS NUMERIC))::INTEGER)
                ) * INTERVAL '1 second')
                ON CONFLICT (target_event_id) DO UPDATE SET
                    dirty_revision = CASE
                        WHEN candidate_target_state.dirty_revision = candidate_target_state.processed_revision
                            THEN candidate_target_state.dirty_revision + 1
                        WHEN candidate_target_state.claimed_revision IS NOT NULL
                             AND candidate_target_state.dirty_revision = candidate_target_state.claimed_revision
                            THEN candidate_target_state.dirty_revision + 1
                        ELSE candidate_target_state.dirty_revision
                    END,
                    attempt_count = 0,
                    last_error_code = NULL,
                    dirty_not_before = EXCLUDED.dirty_not_before,
                    next_attempt_at = CASE WHEN candidate_target_state.claimed_revision IS NULL
                        THEN CURRENT_TIMESTAMP ELSE candidate_target_state.next_attempt_at END,
                    updated_at = CURRENT_TIMESTAMP
                """)
                .param("targetId", targetId)
                .param("baseSeconds", IMPACT_DEBOUNCE_BASE_SECONDS)
                .param("maxExtraSeconds", IMPACT_DEBOUNCE_MAX_EXTRA_SECONDS)
                .param("jobsPerDelaySecond", IMPACT_JOBS_PER_DELAY_SECOND)
                .update();
    }

    private void saveInbox(UUID messageId, CandidateEventFacts facts) {
        jdbc.sql("""
                INSERT INTO candidate_message_inbox (message_id, event_id, event_facts_version, payload_fingerprint)
                VALUES (:messageId, :eventId, :version, :fingerprint)
                """)
                .param("messageId", messageId)
                .param("eventId", facts.eventId())
                .param("version", facts.eventFactsVersion())
                .param("fingerprint", facts.fingerprint().value())
                .update();
    }

    private void recordProjection(ProjectionOutcome outcome, CandidateEventFacts facts, int impacted) {
        telemetry.projection(outcome.name());
        log.info(
                "candidate projection outcome={} eventId={} factsVersion={} fingerprint={} impacted={}",
                outcome,
                facts.eventId(),
                facts.eventFactsVersion(),
                facts.fingerprint(),
                impacted);
    }

    private static OffsetDateTime offset(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
