package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFacts;
import dev.vlfors.chainnews.events.causalcontext.CausalAnalysisContextReader;
import dev.vlfors.chainnews.events.causalcontext.CausalEventEntity;
import dev.vlfors.chainnews.events.causalcontext.CausalEventFacts;
import dev.vlfors.chainnews.events.causalcontext.EventContextRequest;
import dev.vlfors.chainnews.events.causalcontext.EventContextResult;
import dev.vlfors.chainnews.events.causalcontext.EventEvidenceItem;
import dev.vlfors.chainnews.events.causalcontext.EventEvidenceSet;
import dev.vlfors.chainnews.events.causalcontext.EventPairRequest;
import dev.vlfors.chainnews.events.candidatefacts.TemporalEvidence;
import dev.vlfors.chainnews.events.causalcontext.RelationClaimEvidence;
import dev.vlfors.chainnews.events.causalcontext.RelationClaimEvidenceSet;
import dev.vlfors.chainnews.events.causalcontext.DossierDependency;
import dev.vlfors.chainnews.events.causalcontext.ReviewerDossierRequest;
import dev.vlfors.chainnews.events.causalcontext.ReviewerDossierSnapshot;
import dev.vlfors.chainnews.events.causalcontext.ReviewerDossierVersion;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Component
class JdbcCausalAnalysisContextReader implements CausalAnalysisContextReader {
    private static final TypeReference<List<EventEvidenceItem>> ITEMS = new TypeReference<>() {};
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    JdbcCausalAnalysisContextReader(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean historyReady() {
        return jdbc.sql("SELECT 1 FROM event_history_backfill_state WHERE singleton")
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    @Override
    @Transactional(readOnly = true)
    public List<EventContextResult> read(Collection<EventContextRequest> requests) {
        var distinct = new ArrayList<>(new LinkedHashSet<>(requests));
        if (distinct.isEmpty()) return List.of();
        Set<UUID> ids = new LinkedHashSet<>();
        Set<Long> factsVersions = new LinkedHashSet<>();
        Set<Long> membershipVersions = new LinkedHashSet<>();
        distinct.forEach(it -> {
            ids.add(it.eventId());
            factsVersions.add(it.eventFactsVersion());
            membershipVersions.add(it.membershipVersion());
        });
        var current = new HashMap<UUID, Long>();
        jdbc.sql("SELECT event_id, event_facts_version FROM event_candidate_facts_state WHERE event_id IN (:ids)")
                .param("ids", ids)
                .query((row, n) -> Map.entry(row.getObject("event_id", UUID.class), row.getLong("event_facts_version")))
                .list()
                .forEach(it -> current.put(it.getKey(), it.getValue()));
        var facts = new HashMap<String, CausalEventFacts>();
        jdbc.sql("""
                SELECT event_id, event_facts_version, facts_fingerprint, facts::text AS facts
                FROM event_candidate_facts_history
                WHERE event_id IN (:ids) AND event_facts_version IN (:versions)
                """)
                .param("ids", ids)
                .param("versions", factsVersions)
                .query((row, n) -> map(
                        objectMapper.readValue(row.getString("facts"), CanonicalEventFacts.class),
                        row.getString("facts_fingerprint").strip()))
                .list()
                .forEach(it -> facts.put(it.eventId() + ":" + it.eventFactsVersion(), it));
        var evidence = new HashMap<String, StoredEvidence>();
        jdbc.sql("""
                SELECT event_id, membership_version, evidence_set_fingerprint, items::text AS items
                FROM event_evidence_history
                WHERE event_id IN (:ids) AND membership_version IN (:versions)
                """)
                .param("ids", ids)
                .param("versions", membershipVersions)
                .query(this::evidence)
                .list()
                .forEach(it -> evidence.put(it.eventId() + ":" + it.membershipVersion(), it));
        var earliest = new HashMap<UUID, StoredEvidence>();
        jdbc.sql("""
                SELECT DISTINCT ON (event_id) event_id, membership_version, evidence_set_fingerprint, items::text AS items
                FROM event_evidence_history WHERE event_id IN (:ids)
                ORDER BY event_id, membership_version
                """).param("ids", ids).query(this::evidence).list().forEach(it -> earliest.put(it.eventId(), it));

        var results = new ArrayList<EventContextResult>(distinct.size());
        for (var request : distinct) {
            var currentVersion = current.getOrDefault(request.eventId(), 0L);
            if (request.eventFactsVersion() < currentVersion) {
                results.add(
                        new EventContextResult(request, EventContextResult.Status.STALE, currentVersion, null, null));
                continue;
            }
            var foundFacts = facts.get(request.eventId() + ":" + request.eventFactsVersion());
            var foundEvidence = evidenceFor(request, evidence, earliest.get(request.eventId()));
            if (foundFacts == null || foundEvidence == null) {
                results.add(new EventContextResult(
                        request, EventContextResult.Status.HISTORY_MISSING, currentVersion, null, null));
            } else {
                results.add(new EventContextResult(
                        request, EventContextResult.Status.FOUND, currentVersion, foundFacts, foundEvidence));
            }
        }
        return List.copyOf(results);
    }

    @Override
    @Transactional(readOnly = true)
    public List<RelationClaimEvidenceSet> findRelationClaims(Collection<EventPairRequest> pairs) {
        var distinct = new ArrayList<>(new LinkedHashSet<>(pairs));
        if (distinct.isEmpty()) return List.of();
        Set<UUID> ids = new LinkedHashSet<>();
        distinct.forEach(pair -> {
            ids.add(pair.firstEventId());
            ids.add(pair.secondEventId());
        });
        var byPair = new HashMap<Set<UUID>, List<RelationClaimEvidence>>();
        jdbc.sql("""
                SELECT link.cause_event_id, link.effect_event_id, claim.id AS claim_id, run.article_id,
                       claim.cause_mention_id, claim.effect_mention_id, article.language,
                       lower(btrim(article.publisher)) AS publisher_key, article.published_at,
                       claim.kind, claim.cue, claim.attribution, claim.attributed_to, claim.hedged,
                       claim.mechanism, claim.evidence->0->>'quote' AS quote,
                       claim.contract_version, claim.author_presents_as_explanation, claim.polarity,
                       'LEGACY_BOUND' AS binding_state, TRUE AS canonical, run.content_hash,
                       (claim.evidence->0->>'startOffset')::integer AS start_offset,
                       (claim.evidence->0->>'endOffset')::integer AS end_offset
                FROM event_relation_claim_links link
                JOIN event_relation_claims claim ON claim.id = ANY(link.claim_ids)
                JOIN event_extraction_runs run ON run.id = claim.extraction_run_id
                JOIN articles article ON article.id = run.article_id
                WHERE link.status = 'ACTIVE'
                  AND claim.contract_version = 1
                  AND link.cause_event_id IN (:ids) AND link.effect_event_id IN (:ids)
                UNION ALL
                SELECT link.cause_event_id, link.effect_event_id, claim.id AS claim_id, run.article_id,
                       claim.cause_mention_id, claim.effect_mention_id, article.language,
                       lower(btrim(article.publisher)) AS publisher_key, article.published_at,
                       claim.kind, claim.cue, claim.attribution, claim.attributed_to, claim.hedged,
                       claim.mechanism, claim.evidence->0->>'quote' AS quote,
                       claim.contract_version, claim.author_presents_as_explanation, claim.polarity,
                       COALESCE(binding.state, 'LEGACY_BOUND') AS binding_state, TRUE AS canonical, run.content_hash,
                       (claim.evidence->0->>'startOffset')::integer AS start_offset,
                       (claim.evidence->0->>'endOffset')::integer AS end_offset
                FROM event_relation_proposition_links link
                JOIN event_relation_claims claim ON claim.id = ANY(link.proposition_ids)
                LEFT JOIN event_relation_proposition_binding_versions binding
                  ON binding.proposition_id = claim.id AND binding.current
                JOIN event_mention_assignment_versions cause_assignment
                  ON cause_assignment.mention_id = claim.cause_mention_id AND cause_assignment.current
                 AND cause_assignment.state = 'ASSIGNED'
                 AND cause_assignment.event_id = link.cause_event_id
                JOIN event_mention_assignment_versions effect_assignment
                  ON effect_assignment.mention_id = claim.effect_mention_id AND effect_assignment.current
                 AND effect_assignment.state = 'ASSIGNED'
                 AND effect_assignment.event_id = link.effect_event_id
                JOIN event_extraction_runs run ON run.id = claim.extraction_run_id
                JOIN articles article ON article.id = run.article_id
                WHERE link.status = 'ACTIVE'
                  AND claim.contract_version = 2
                  AND link.cause_event_id IN (:ids) AND link.effect_event_id IN (:ids)
                  AND (binding.proposition_id IS NULL OR (
                      binding.state = 'BOUND'
                      AND binding.cause_event_id = link.cause_event_id
                      AND binding.effect_event_id = link.effect_event_id
                      AND binding.cause_assignment_version = cause_assignment.assignment_version
                      AND binding.effect_assignment_version = effect_assignment.assignment_version
                  ))
                UNION ALL
                SELECT CASE WHEN pending.unresolved_side = 'CAUSE' THEN admissible.event_id
                            ELSE pending.resolved_event_id END,
                       CASE WHEN pending.unresolved_side = 'EFFECT' THEN admissible.event_id
                            ELSE pending.resolved_event_id END,
                       claim.id AS claim_id, run.article_id,
                       claim.cause_mention_id, claim.effect_mention_id, article.language,
                       lower(btrim(article.publisher)) AS publisher_key, article.published_at,
                       claim.kind, claim.cue, claim.attribution, claim.attributed_to, claim.hedged,
                       claim.mechanism, claim.evidence->0->>'quote' AS quote,
                       claim.contract_version, claim.author_presents_as_explanation, claim.polarity,
                       pending.status AS binding_state, FALSE AS canonical, run.content_hash,
                       (claim.evidence->0->>'startOffset')::integer AS start_offset,
                       (claim.evidence->0->>'endOffset')::integer AS end_offset
                FROM event_relation_proposition_pending pending
                JOIN event_relation_claims claim ON claim.id = pending.proposition_id
                JOIN event_extraction_runs run ON run.id = claim.extraction_run_id
                JOIN articles article ON article.id = run.article_id
                JOIN LATERAL unnest(pending.admissible_event_ids) AS admissible(event_id) ON TRUE
                WHERE pending.status IN ('PENDING_CAUSE_BINDING', 'PENDING_EFFECT_BINDING')
                  AND claim.contract_version = 2
                  AND pending.resolved_event_id IN (:ids)
                  AND admissible.event_id IN (:ids)
                  AND pending.resolved_event_id <> admissible.event_id
                  AND NOT EXISTS (
                      SELECT 1 FROM event_relation_proposition_links link
                      WHERE link.status = 'ACTIVE' AND claim.id = ANY(link.proposition_ids)
                  )
                ORDER BY claim_id
                """)
                .param("ids", ids)
                .query((row, n) -> {
                    var claimId = row.getObject("claim_id", UUID.class);
                    var cause = row.getObject("cause_event_id", UUID.class);
                    var effect = row.getObject("effect_event_id", UUID.class);
                    var articleId = row.getObject("article_id", UUID.class);
                    var kind = row.getString("kind");
                    var quote = row.getString("quote").strip();
                    var contractVersion = row.getInt("contract_version");
                    var polarity = row.getString("polarity");
                    var authorPresents = row.getObject("author_presents_as_explanation", Boolean.class);
                    var legacyProvenance =
                            articleId + "\0" + claimId + "\0" + cause + "\0" + effect + "\0" + kind + "\0" + quote;
                    var provenance = contractVersion == 2
                            ? legacyProvenance + "\0proposition\0" + authorPresents + "\0" + polarity
                            : legacyProvenance;
                    return new RelationClaimEvidence(
                            claimId,
                            cause,
                            effect,
                            row.getObject("cause_mention_id", UUID.class),
                            row.getObject("effect_mention_id", UUID.class),
                            articleId,
                            row.getString("publisher_key"),
                            row.getObject("published_at", OffsetDateTime.class).toInstant(),
                            row.getString("language").strip(),
                            kind,
                            row.getString("cue"),
                            row.getString("attribution"),
                            row.getString("attributed_to"),
                            row.getBoolean("hedged"),
                            row.getString("mechanism"),
                            quote,
                            EventEvidenceHistory.sha256(provenance),
                            contractVersion,
                            authorPresents,
                            polarity,
                            row.getString("binding_state"),
                            row.getBoolean("canonical"),
                            row.getString("content_hash"),
                            row.getObject("start_offset", Integer.class),
                            row.getObject("end_offset", Integer.class),
                            EventEvidenceHistory.sha256(quote));
                })
                .list()
                .forEach(claim -> byPair.computeIfAbsent(
                                Set.of(claim.causeEventId(), claim.effectEventId()), key -> new ArrayList<>())
                        .add(claim));
        return distinct.stream()
                .map(pair -> {
                    var claims = byPair.getOrDefault(Set.of(pair.firstEventId(), pair.secondEventId()), List.of());
                    var fingerprint = EventEvidenceHistory.sha256(claims.stream()
                            .map(RelationClaimEvidence::provenanceFingerprint)
                            .sorted()
                            .collect(Collectors.joining(",")));
                    return new RelationClaimEvidenceSet(pair, fingerprint, claims);
                })
                .toList();
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<ReviewerDossierSnapshot> readDossiers(Collection<ReviewerDossierRequest> requests) {
        var distinct = new ArrayList<>(new LinkedHashSet<>(requests));
        if (distinct.isEmpty()) return List.of();
        var contextRequests = distinct.stream()
                .flatMap(request -> Stream.of(request.source(), request.target()))
                .distinct()
                .toList();
        var contexts = read(contextRequests).stream()
                .collect(Collectors.toMap(EventContextResult::request, Function.identity()));
        var claimSets = findRelationClaims(distinct.stream()
                        .map(request -> new EventPairRequest(
                                request.source().eventId(), request.target().eventId()))
                        .toList())
                .stream()
                .collect(Collectors.toMap(RelationClaimEvidenceSet::pair, Function.identity()));
        var result = new ArrayList<ReviewerDossierSnapshot>(distinct.size());
        for (var request : distinct) {
            var source = contexts.get(request.source());
            var target = contexts.get(request.target());
            var pair = new EventPairRequest(
                    request.source().eventId(), request.target().eventId());
            var claims = claimSets.getOrDefault(
                    pair, new RelationClaimEvidenceSet(pair, EventEvidenceHistory.sha256(""), List.of()));
            var dependencies = dependencies(source, target, claims);
            var allowList = new TreeSet<String>();
            if (source.evidence() != null)
                source.evidence().items().forEach(item -> allowList.add(item.provenanceFingerprint()));
            if (target.evidence() != null)
                target.evidence().items().forEach(item -> allowList.add(item.provenanceFingerprint()));
            claims.claims().forEach(claim -> allowList.add(claim.provenanceFingerprint()));
            var dependencyFingerprint = EventEvidenceHistory.sha256(dependencies.stream()
                    .map(DossierDependency::canonical)
                    .sorted()
                    .collect(Collectors.joining(",")));
            var dossierFingerprint = EventEvidenceHistory.sha256(
                    "reviewer-dossier-v1|" + request + "|" + dependencyFingerprint + "|" + String.join(",", allowList));
            result.add(new ReviewerDossierSnapshot(
                    request,
                    source,
                    target,
                    claims,
                    dependencies,
                    List.copyOf(allowList),
                    dependencyFingerprint,
                    dossierFingerprint));
        }
        return List.copyOf(result);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean dossiersCurrent(Collection<ReviewerDossierSnapshot> snapshots) {
        var expected = snapshots.stream()
                .collect(Collectors.toMap(
                        ReviewerDossierSnapshot::request, ReviewerDossierSnapshot::dossierFingerprint));
        var current = readDossiers(expected.keySet()).stream()
                .collect(Collectors.toMap(
                        ReviewerDossierSnapshot::request, ReviewerDossierSnapshot::dossierFingerprint));
        return expected.equals(current);
    }

    @Override
    @Transactional
    public boolean lockDossiersCurrent(Collection<ReviewerDossierVersion> versions) {
        var distinct = new ArrayList<>(new LinkedHashSet<>(versions));
        if (distinct.isEmpty()) return true;
        var eventIds = distinct.stream()
                .flatMap(version -> Stream.of(
                        version.request().source().eventId(),
                        version.request().target().eventId()))
                .collect(Collectors.toCollection(TreeSet::new));
        // Assignment and binding writers take the same locks in this canonical order. They are
        // transaction-scoped, so no dossier dependency can change after the final read and before commit.
        eventIds.forEach(eventId -> jdbc.sql("""
                        SELECT pg_advisory_xact_lock(
                            hashtextextended('reviewer-dossier-event-v1:' || :id, 0))
                        """)
                .param("id", eventId.toString())
                .query((row, number) -> Boolean.TRUE)
                .single());
        var locked = jdbc.sql("SELECT id FROM events WHERE id IN (:ids) ORDER BY id")
                .param("ids", eventIds)
                .query(UUID.class)
                .list();
        if (locked.size() != eventIds.size()) return false;
        var expected = distinct.stream()
                .collect(Collectors.toMap(ReviewerDossierVersion::request, ReviewerDossierVersion::dossierFingerprint));
        var current = readDossiers(expected.keySet()).stream()
                .collect(Collectors.toMap(
                        ReviewerDossierSnapshot::request, ReviewerDossierSnapshot::dossierFingerprint));
        return expected.equals(current);
    }

    private List<DossierDependency> dependencies(
            EventContextResult source, EventContextResult target, RelationClaimEvidenceSet claims) {
        var result = new ArrayList<DossierDependency>();
        addContextDependencies(result, source);
        addContextDependencies(result, target);
        var mentionIds = new LinkedHashSet<UUID>();
        if (source.evidence() != null) source.evidence().items().forEach(item -> mentionIds.add(item.mentionId()));
        if (target.evidence() != null) target.evidence().items().forEach(item -> mentionIds.add(item.mentionId()));
        claims.claims().forEach(claim -> {
            mentionIds.add(claim.causeMentionId());
            mentionIds.add(claim.effectMentionId());
        });
        if (!mentionIds.isEmpty()) {
            result.addAll(jdbc.sql("""
                    SELECT mention_id, assignment_version, state, material_fingerprint
                    FROM event_mention_assignment_versions
                    WHERE current AND mention_id IN (:ids)
                    ORDER BY mention_id
                    """)
                    .param("ids", mentionIds)
                    .query((row, number) -> new DossierDependency(
                            "ASSIGNMENT",
                            row.getObject("mention_id", UUID.class),
                            row.getLong("assignment_version"),
                            row.getString("state"),
                            row.getString("material_fingerprint").strip()))
                    .list());
        }
        var claimIds = claims.claims().stream()
                .map(RelationClaimEvidence::claimId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (!claimIds.isEmpty()) {
            result.addAll(jdbc.sql("""
                    SELECT proposition_id, binding_version, state, material_fingerprint
                    FROM event_relation_proposition_binding_versions
                    WHERE current AND proposition_id IN (:ids)
                    ORDER BY proposition_id
                    """)
                    .param("ids", claimIds)
                    .query((row, number) -> new DossierDependency(
                            "BINDING",
                            row.getObject("proposition_id", UUID.class),
                            row.getLong("binding_version"),
                            row.getString("state"),
                            row.getString("material_fingerprint").strip()))
                    .list());
        }
        return result.stream()
                .sorted(Comparator.comparing(DossierDependency::canonical))
                .toList();
    }

    private static void addContextDependencies(List<DossierDependency> result, EventContextResult context) {
        var eventId = context.request().eventId();
        result.add(new DossierDependency(
                "EVENT_FACTS",
                eventId,
                context.request().eventFactsVersion(),
                context.status().name(),
                context.facts() == null ? "-" : context.facts().factsFingerprint()));
        result.add(new DossierDependency(
                "EVENT_MEMBERSHIP",
                eventId,
                context.request().membershipVersion(),
                context.status().name(),
                context.evidence() == null ? "-" : context.evidence().evidenceSetFingerprint()));
    }

    private static EventEvidenceSet evidenceFor(
            EventContextRequest request, Map<String, StoredEvidence> exact, StoredEvidence earliest) {
        var found = exact.get(request.eventId() + ":" + request.membershipVersion());
        if (found != null) return found.toSet(request.membershipVersion(), false);
        // Versions before the first recorded one predate history and cannot be restored.
        if (earliest != null && request.membershipVersion() < earliest.membershipVersion()) {
            return earliest.toSet(request.membershipVersion(), true);
        }
        return null;
    }

    private StoredEvidence evidence(ResultSet row, int number) throws SQLException {
        return new StoredEvidence(
                row.getObject("event_id", UUID.class),
                row.getLong("membership_version"),
                row.getString("evidence_set_fingerprint").strip(),
                objectMapper.readValue(row.getString("items"), ITEMS));
    }

    /**
     * REL-46: a publication-fallback interval only widens Candidate Search; causality sees the time as unknown,
     * so temporal order stays INDETERMINATE and can never be confirmed by that approximation.
     */
    /**
     * A stated interval is the event time. Observation time, relative order and unknown time stay
     * beside it. Publication order is not copied into the event interval.
     */
    public static CausalEventFacts map(CanonicalEventFacts facts, String fingerprint) {
        var versioned = facts.temporal() != null && facts.temporal().contractVersion() >= TemporalEvidence.VERSION;
        var stated = versioned
                ? facts.temporal().statedInterval()
                : facts.timeBasis() == CanonicalEventFacts.TimeBasis.STATED;
        var temporal = facts.temporal();
        return new CausalEventFacts(
                facts.eventId(),
                facts.eventFactsVersion(),
                fingerprint,
                facts.effectiveTypeLabel(),
                stated ? facts.timeStart() : null,
                stated ? facts.timeEndExclusive() : null,
                stated ? facts.timeGranularity().name() : CanonicalEventFacts.TimeGranularity.UNKNOWN.name(),
                facts.lifecycleStatus().name(),
                facts.entities().stream()
                        .map(entity -> new CausalEventEntity(
                                entity.entityId(), entity.entityPolicyKey(), entity.role(), entity.provisional()))
                        .toList(),
                temporal == null || !versioned ? null : temporal.kind().name(),
                temporal == null || !versioned ? null : temporal.observationTime(),
                temporal == null || !versioned ? null : temporal.relativeOrder(),
                temporal == null || !versioned ? null : temporal.provenance());
    }

    private record StoredEvidence(
            UUID eventId, long membershipVersion, String fingerprint, List<EventEvidenceItem> items) {
        EventEvidenceSet toSet(long requested, boolean baseline) {
            return new EventEvidenceSet(eventId, requested, membershipVersion, fingerprint, baseline, items);
        }
    }
}
