package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.candidatefacts.CandidateEventEntity;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFacts;
import dev.vlfors.chainnews.events.candidatefacts.CandidateEventType;
import dev.vlfors.chainnews.events.candidatefacts.TemporalEvidence;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/** Builds the public candidate-facts view without exposing Event persistence. */
@Component
public class CanonicalEventFactsView {
    private static final String UNSET_FINGERPRINT = "0".repeat(64);
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    /** REL-46: an OCCURRED event without a stated time happened at most this long before its first article. */
    static final Duration PUBLICATION_FALLBACK_WINDOW = Duration.ofDays(7);

    private final EventEvidenceHistory evidenceHistory;
    private final boolean publicationFallback;
    private final boolean temporalEvidenceV2;

    @Autowired
    CanonicalEventFactsView(
            JdbcClient jdbc,
            ObjectMapper objectMapper,
            EventEvidenceHistory evidenceHistory,
            @Value("${chainnews.events.time.publication-fallback-enabled:true}") boolean publicationFallback,
            @Value("${chainnews.events.time.temporal-evidence-v2-enabled:false}") boolean temporalEvidenceV2) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.evidenceHistory = evidenceHistory;
        this.publicationFallback = publicationFallback;
        this.temporalEvidenceV2 = temporalEvidenceV2;
    }

    CanonicalEventFactsView(JdbcClient jdbc, ObjectMapper objectMapper, EventEvidenceHistory evidenceHistory) {
        this(jdbc, objectMapper, evidenceHistory, true, false);
    }

    public Optional<View> find(UUID eventId) {
        return jdbc.sql("""
                SELECT event.id, event.canonical_type, event.raw_type_label, event.classification_state,
                       event.classification_version, event.canonical_constraints::text AS constraints,
                       event.membership_version, event.consistency_status, event.identity_status,
                       event.lifecycle_status,
                       (SELECT MAX(snapshot_version) FROM event_constraint_snapshots snapshot
                         WHERE snapshot.event_id = event.id) AS snapshot_version,
                       state.event_facts_version,
                       (SELECT min(article.published_at)
                          FROM event_mention_assignments assignment
                          JOIN event_mentions mention ON mention.id = assignment.mention_id
                          JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                          JOIN articles article ON article.id = run.article_id
                         WHERE assignment.event_id = event.id AND assignment.active) AS first_published_at
                FROM events event
                LEFT JOIN event_candidate_facts_state state ON state.event_id = event.id
                WHERE event.id = :eventId
                """)
                .param("eventId", eventId)
                .query((row, number) -> {
                    var constraints = readConstraints(row.getString("constraints"));
                    var entities = entities(constraints.identities());
                    var interval = constraints.time().interval().orElse(null);
                    var lifecycle = lifecycle(row.getString("lifecycle_status"));
                    var granularity = CanonicalEventFacts.TimeGranularity.valueOf(
                            constraints.time().sourceGranularity().name());
                    Instant start = interval == null ? null : interval.startInclusive();
                    Instant end = interval == null ? null : interval.endExclusive();
                    var basis = CanonicalEventFacts.TimeBasis.STATED;
                    var firstPublished = row.getObject("first_published_at", OffsetDateTime.class);
                    TemporalEvidence temporal;
                    if (interval != null) {
                        temporal = temporalEvidenceV2
                                ? TemporalEvidence.statedInterval(
                                        "stated-interval", firstPublished == null ? null : firstPublished.toInstant())
                                : null;
                    } else if (temporalEvidenceV2) {
                        var expression = relativeExpression(eventId);
                        if (expression != null) temporal = TemporalEvidence.relative(expression, "mention-expression");
                        else if (firstPublished != null) {
                            temporal = TemporalEvidence.observation(firstPublished.toInstant(), "first-publication");
                        } else temporal = TemporalEvidence.unknown("no-time");
                        granularity = CanonicalEventFacts.TimeGranularity.UNKNOWN;
                    } else if (publicationFallback
                            && firstPublished != null
                            && lifecycle == CanonicalEventFacts.LifecycleStatus.OCCURRED) {
                        end = firstPublished.toInstant();
                        start = end.minus(PUBLICATION_FALLBACK_WINDOW);
                        granularity = CanonicalEventFacts.TimeGranularity.DAY;
                        basis = CanonicalEventFacts.TimeBasis.PUBLICATION_FALLBACK;
                        temporal = null;
                    } else {
                        temporal = null;
                    }
                    var facts = new CanonicalEventFacts(
                            eventId,
                            row.getObject("event_facts_version", Long.class) == null
                                    ? 1
                                    : row.getLong("event_facts_version"),
                            row.getLong("membership_version"),
                            row.getLong("snapshot_version"),
                            candidateType(row.getString("canonical_type")),
                            start,
                            end,
                            granularity,
                            lifecycle,
                            CanonicalEventFacts.ConsistencyStatus.valueOf(row.getString("consistency_status")),
                            CanonicalEventFacts.IdentityStatus.valueOf(row.getString("identity_status")),
                            entities,
                            basis,
                            temporal,
                            row.getString("raw_type_label"),
                            row.getString("classification_state"),
                            row.getLong("classification_version"));
                    return new View(facts, fingerprint(facts));
                })
                .optional();
    }

    /**
     * Returns facts carrying the shared v2/bootstrap facts version. The version row is
     * locked before the facts are read, so a concurrent writer cannot be overtaken by
     * older facts under a newer version. Joins the caller's transaction if present.
     */
    @Transactional
    public Optional<CanonicalEventFacts> findVersioned(UUID eventId) {
        return findVersionedState(eventId).map(VersionedFacts::facts);
    }

    /**
     * Same as {@link #findVersioned} and also reports whether an already published
     * version was advanced. Every returned version is recorded in the immutable facts
     * history, and the evidence set of the current membership version is recorded once.
     */
    @Transactional
    public Optional<VersionedFacts> findVersionedState(UUID eventId) {
        // Writers lock the Event row before versioning; taking it first keeps one lock order.
        var membershipVersion = jdbc.sql("SELECT membership_version FROM events WHERE id = :eventId FOR SHARE")
                .param("eventId", eventId)
                .query(Long.class)
                .optional();
        if (membershipVersion.isEmpty()) return Optional.empty();
        var state = lockFactsState(eventId);
        return find(eventId).map(view -> {
            var raw = view.facts();
            var version = advanceFactsVersion(eventId, state, view.fingerprint());
            var facts = new CanonicalEventFacts(
                    raw.eventId(),
                    version,
                    raw.membershipVersion(),
                    raw.snapshotVersion(),
                    raw.eventType(),
                    raw.timeStart(),
                    raw.timeEndExclusive(),
                    raw.timeGranularity(),
                    raw.lifecycleStatus(),
                    raw.consistencyStatus(),
                    raw.identityStatus(),
                    raw.entities(),
                    raw.timeBasis(),
                    raw.temporal());
            facts = new CanonicalEventFacts(
                    facts.eventId(),
                    facts.eventFactsVersion(),
                    facts.membershipVersion(),
                    facts.snapshotVersion(),
                    facts.eventType(),
                    facts.timeStart(),
                    facts.timeEndExclusive(),
                    facts.timeGranularity(),
                    facts.lifecycleStatus(),
                    facts.consistencyStatus(),
                    facts.identityStatus(),
                    facts.entities(),
                    facts.timeBasis(),
                    facts.temporal(),
                    raw.rawTypeLabel(),
                    raw.classificationState(),
                    raw.classificationVersion());
            recordFactsHistory(facts, view.fingerprint());
            evidenceHistory.record(eventId, membershipVersion.orElseThrow());
            var advanced = version != state.version() && !state.fingerprint().equals(UNSET_FINGERPRINT);
            return new VersionedFacts(facts, advanced);
        });
    }

    private void recordFactsHistory(CanonicalEventFacts facts, String fingerprint) {
        jdbc.sql("""
                INSERT INTO event_candidate_facts_history (event_id, event_facts_version, facts_fingerprint, facts)
                VALUES (:eventId, :version, :fingerprint, CAST(:facts AS JSONB))
                ON CONFLICT (event_id, event_facts_version) DO NOTHING
                """)
                .param("eventId", facts.eventId())
                .param("version", facts.eventFactsVersion())
                .param("fingerprint", fingerprint)
                .param("facts", objectMapper.writeValueAsString(facts))
                .update();
    }

    private FactsState lockFactsState(UUID eventId) {
        jdbc.sql("""
                INSERT INTO event_candidate_facts_state (event_id, event_facts_version, facts_fingerprint)
                VALUES (:eventId, 1, :fingerprint)
                ON CONFLICT (event_id) DO NOTHING
                """)
                .param("eventId", eventId)
                .param("fingerprint", UNSET_FINGERPRINT)
                .update();
        return jdbc.sql("""
                SELECT event_facts_version, facts_fingerprint
                FROM event_candidate_facts_state WHERE event_id = :eventId FOR UPDATE
                """)
                .param("eventId", eventId)
                .query((row, number) -> new FactsState(
                        row.getLong("event_facts_version"),
                        row.getString("facts_fingerprint").strip()))
                .single();
    }

    private long advanceFactsVersion(UUID eventId, FactsState state, String fingerprint) {
        if (state.fingerprint().equals(fingerprint)) return state.version();
        var next = state.fingerprint().equals(UNSET_FINGERPRINT) ? state.version() : state.version() + 1;
        jdbc.sql("""
                UPDATE event_candidate_facts_state SET event_facts_version = :version,
                    facts_fingerprint = :fingerprint, updated_at = CURRENT_TIMESTAMP
                WHERE event_id = :eventId
                """)
                .param("version", next)
                .param("fingerprint", fingerprint)
                .param("eventId", eventId)
                .update();
        return next;
    }

    public List<UUID> idsAfter(UUID cursor, int limit) {
        return jdbc.sql("SELECT id FROM events WHERE id > :cursor ORDER BY id LIMIT :limit")
                .param("cursor", cursor)
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    private List<CandidateEventEntity> entities(ConfirmedIdentityFacts identities) {
        var referenced = new LinkedHashSet<UUID>();
        identities.participantIdsByRole().values().forEach(referenced::addAll);
        referenced.addAll(identities.locationIds());
        if (referenced.isEmpty()) return List.of();
        var details = jdbc
                .sql("""
                SELECT id, entity_type, normalized_name, status FROM entities WHERE id IN (:ids)
                """)
                .param("ids", referenced)
                .query((row, number) -> Map.entry(
                        row.getObject("id", UUID.class),
                        new EntityDetails(
                                row.getString("entity_type"),
                                row.getString("normalized_name"),
                                row.getString("status"))))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        var groups = anchorGroups(referenced);
        var result = new ArrayList<CandidateEventEntity>();
        identities
                .participantIdsByRole()
                .forEach((role, ids) -> ids.forEach(id -> addEntity(result, details, groups, identities, id, role)));
        identities
                .locationIds()
                .forEach(id -> addEntity(result, details, groups, identities, id, EventArgumentRole.LOCATION));
        return result.stream()
                .sorted(Comparator.comparing(
                                (CandidateEventEntity it) -> it.entityId().toString())
                        .thenComparing(CandidateEventEntity::role))
                .toList();
    }

    private static void addEntity(
            List<CandidateEventEntity> result,
            Map<UUID, EntityDetails> details,
            Map<UUID, String> groups,
            ConfirmedIdentityFacts identities,
            UUID id,
            EventArgumentRole role) {
        var detail = details.get(id);
        if (detail == null) return;
        result.add(new CandidateEventEntity(
                id,
                sha256(detail.type() + "\0" + detail.normalizedName()),
                1,
                role.name(),
                identities.provisionalEntityIds().contains(id)
                        || detail.status().equals("PROVISIONAL"),
                groups.get(id)));
    }

    /**
     * Anchor group of each entity that takes part in a typed relation (REL-31): the key of the root reached by
     * walking {@code UNDERLYING_ASSET_OF} and {@code ISSUER_OF} up from the entity (fund → asset → issuer).
     * Entities without relations get no group.
     */
    private Map<UUID, String> anchorGroups(Collection<UUID> ids) {
        var parent = new HashMap<UUID, UUID>();
        var related = new HashSet<UUID>();
        var frontier = new HashSet<UUID>(ids);
        for (var depth = 0; depth < 4 && !frontier.isEmpty(); depth++) {
            var rows = jdbc.sql("""
                    SELECT from_entity_id, to_entity_id FROM entity_relations
                    WHERE to_entity_id IN (:ids) OR from_entity_id IN (:ids)
                    """)
                    .param("ids", frontier)
                    .query((row, number) -> Map.entry(
                            row.getObject("from_entity_id", UUID.class), row.getObject("to_entity_id", UUID.class)))
                    .list();
            var next = new HashSet<UUID>();
            for (var row : rows) {
                related.add(row.getKey());
                related.add(row.getValue());
                if (parent.putIfAbsent(row.getValue(), row.getKey()) == null) next.add(row.getKey());
            }
            next.removeAll(frontier);
            frontier = next;
        }
        if (related.isEmpty()) return Map.of();
        var roots = new HashMap<UUID, UUID>();
        for (var id : ids) {
            if (!related.contains(id)) continue;
            var root = id;
            for (var hop = 0; hop < 4 && parent.containsKey(root); hop++) root = parent.get(root);
            roots.put(id, root);
        }
        if (roots.isEmpty()) return Map.of();
        var rootNames = jdbc
                .sql("SELECT id, entity_type, normalized_name FROM entities WHERE id IN (:ids)")
                .param("ids", new HashSet<>(roots.values()))
                .query((row, number) -> Map.entry(
                        row.getObject("id", UUID.class),
                        sha256("anchor-group-v1\0" + row.getString("entity_type") + "\0"
                                + row.getString("normalized_name"))))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        var result = new HashMap<UUID, String>();
        roots.forEach((id, root) -> {
            var key = rootNames.get(root);
            if (key != null) result.put(id, key);
        });
        return result;
    }

    private StoredConstraints readConstraints(String json) {
        try {
            return objectMapper.readValue(json, StoredConstraints.class);
        } catch (RuntimeException exception) {
            throw new IllegalStateException("invalid canonical Event constraints", exception);
        }
    }

    /** A mention expression with no stated interval is relative-order evidence, not an event time. */
    private String relativeExpression(UUID eventId) {
        return jdbc.sql("""
                SELECT mention.event_time->>'expression' AS expression
                FROM event_mention_assignments assignment
                JOIN event_mentions mention ON mention.id = assignment.mention_id
                WHERE assignment.event_id = :eventId AND assignment.active
                  AND btrim(coalesce(mention.event_time->>'expression', '')) <> ''
                ORDER BY mention.id
                LIMIT 1
                """)
                .param("eventId", eventId)
                .query(String.class)
                .optional()
                .map(String::strip)
                .orElse(null);
    }

    private static CanonicalEventFacts.LifecycleStatus lifecycle(String value) {
        return value == null
                ? CanonicalEventFacts.LifecycleStatus.UNKNOWN
                : CanonicalEventFacts.LifecycleStatus.valueOf(value);
    }

    private static String fingerprint(CanonicalEventFacts facts) {
        var entities = facts.entities().stream()
                .map(it -> it.entityId() + ":" + it.entityPolicyKey()
                        + ":" + it.entityKeyVersion() + ":" + it.role() + ":" + it.provisional()
                        + (it.anchorGroupKey() == null ? "" : ":g=" + it.anchorGroupKey()))
                .collect(Collectors.joining(","));
        return sha256(String.join(
                        "|",
                        facts.effectiveTypeLabel(),
                        String.valueOf(facts.classificationVersion()),
                        String.valueOf(facts.timeStart()),
                        String.valueOf(facts.timeEndExclusive()),
                        facts.timeGranularity().name(),
                        facts.lifecycleStatus().name(),
                        facts.consistencyStatus().name(),
                        facts.identityStatus().name(),
                        entities)
                // Appended only for the fallback, so facts with a stated time keep their fingerprints.
                + (facts.timeBasis() == CanonicalEventFacts.TimeBasis.STATED ? "" : "|basis=" + facts.timeBasis())
                + facts.temporal().fingerprintSuffix());
    }

    private static CandidateEventType candidateType(String value) {
        return value == null ? null : CandidateEventType.valueOf(value);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public record View(CanonicalEventFacts facts, String fingerprint) {}

    public record VersionedFacts(CanonicalEventFacts facts, boolean advanced) {}

    private record FactsState(long version, String fingerprint) {}

    private record EntityDetails(String type, String normalizedName, String status) {}

    private record StoredConstraints(NormalizedEventTime time, ConfirmedIdentityFacts identities) {}
}
