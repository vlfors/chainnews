package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.relationclaims.EventRelationClaimLinkChanged;
import dev.vlfors.chainnews.events.internal.application.port.EventRelationClaimLinkRefresher;
import dev.vlfors.chainnews.events.internal.adapter.observability.RelationClaimTelemetry;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaimSideCheck;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEventSnapshotReader;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.PostdatedCauseCheck;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Derives {@code event_relation_claim_links} from the claims of each article's latest extraction
 * run and the active mention assignments, and writes {@code event-relation-claim.changed.v1} to
 * the outbox whenever a published link appears, changes or disappears. A claim failing
 * {@link RelationClaimSideCheck} is excluded and recorded in {@code deferred_claims}; a link left
 * without usable claims is {@code DEFERRED} and never published, so no candidate arises from it.
 */
@Repository
class JdbcEventRelationClaimLinks implements EventRelationClaimLinkRefresher {

    /** One lock serializes refreshes, so two transactions never derive a link from stale views. */
    static final long REFRESH_LOCK_KEY = 0x6576656e744c696eL;

    static final String AGGREGATE_TYPE = "EVENT_RELATION_CLAIM_LINK";
    /** Publication horizon in which a contradicting report of a claimed cause is looked for. */
    static final Duration POSTDATED_SEARCH_WINDOW = Duration.ofDays(14);

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final RelationClaimTelemetry telemetry;
    private final CanonicalEventSnapshotReader snapshots;
    private final JdbcEventRelationPropositionLinks propositions;
    private final JdbcPendingPropositionBindings pending;

    JdbcEventRelationClaimLinks(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            Clock clock,
            RelationClaimTelemetry telemetry,
            CanonicalEventSnapshotReader snapshots,
            JdbcEventRelationPropositionLinks propositions,
            JdbcPendingPropositionBindings pending) {
        this.telemetry = telemetry;
        this.snapshots = snapshots;
        this.propositions = propositions;
        this.pending = pending;
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void refresh(Collection<UUID> eventIds, UUID correlationId, UUID causationId) {
        refreshAfterResolution(null, eventIds, correlationId, causationId);
    }

    @Override
    @Transactional
    public void refreshAfterResolution(
            UUID mentionId, Collection<UUID> eventIds, UUID correlationId, UUID causationId) {
        var ids = new HashSet<UUID>();
        if (eventIds != null) ids.addAll(eventIds);
        if (mentionId != null) ids.addAll(resolvedCounterparts(mentionId));
        if (mentionId == null && ids.isEmpty()) return;
        jdbcClient
                .sql("SELECT pg_advisory_xact_lock(:key)")
                .param("key", REFRESH_LOCK_KEY)
                .query((row, rowNumber) -> Boolean.TRUE)
                .single();
        if (ids.isEmpty()) return;
        // A changed Event may contradict the date of an earlier claimed cause of its type (PostdatedCauseCheck).
        ids.addAll(possiblyPostdatedCauses(ids));
        var desired = desiredLinks(ids);
        var existing = existingLinks(ids);
        for (var link : existing.values()) {
            if (!desired.containsKey(link.pair()) && !"REMOVED".equals(link.status())) {
                write(link, Derived.removed(link.pair()), correlationId, causationId);
            }
        }
        for (var link : desired.values()) {
            var current = existing.get(link.pair());
            if (current == null) {
                insert(link, correlationId, causationId);
            } else if (!current.fingerprint().equals(link.fingerprint())) {
                write(current, link, correlationId, causationId);
            }
        }
        propositions.refresh(ids, correlationId, causationId);
        pending.refresh(ids, correlationId, causationId);
    }

    /** The resolved side of a v2 proposition whose other mention is the one just deferred. */
    private List<UUID> resolvedCounterparts(UUID mentionId) {
        return jdbcClient
                .sql("""
                SELECT effect.event_id
                FROM event_relation_claims claim
                JOIN event_mention_assignments effect
                  ON effect.mention_id = claim.effect_mention_id AND effect.active
                WHERE claim.cause_mention_id = :mentionId
                  AND claim.contract_version = 2
                  AND claim.author_presents_as_explanation
                  AND claim.polarity = 'SUPPORTS'
                  AND NOT claim.negated
                UNION
                SELECT cause.event_id
                FROM event_relation_claims claim
                JOIN event_mention_assignments cause
                  ON cause.mention_id = claim.cause_mention_id AND cause.active
                WHERE claim.effect_mention_id = :mentionId
                  AND claim.contract_version = 2
                  AND claim.author_presents_as_explanation
                  AND claim.polarity = 'SUPPORTS'
                  AND NOT claim.negated
                """)
                .param("mentionId", mentionId)
                .query(UUID.class)
                .list();
    }

    private Map<Pair, Derived> desiredLinks(Set<UUID> ids) {
        var claims = jdbcClient
                .sql("""
                        SELECT claim.id, cause.event_id AS cause_event_id,
                               effect.event_id AS effect_event_id, claim.kind, article.publisher,
                               run.article_id, article.published_at,
                               claim.attribution, claim.attributed_to,
                               cause_mention.event_type AS cause_event_type,
                               cause_mention.arguments AS cause_arguments
                        FROM event_relation_claims claim
                        JOIN event_extraction_runs run ON run.id = claim.extraction_run_id
                        JOIN articles article ON article.id = run.article_id
                        JOIN event_mentions cause_mention ON cause_mention.id = claim.cause_mention_id
                        JOIN event_mention_assignments cause
                          ON cause.mention_id = claim.cause_mention_id AND cause.active
                        JOIN event_mention_assignments effect
                          ON effect.mention_id = claim.effect_mention_id AND effect.active
                        WHERE (cause.event_id IN (:ids) OR effect.event_id IN (:ids))
                          AND claim.contract_version = 1
                          AND NOT claim.negated
                          AND NOT EXISTS (
                              SELECT 1
                              FROM event_extraction_run_supersessions supersession
                              WHERE supersession.superseded_run_id = claim.extraction_run_id
                          )
                        """)
                .param("ids", List.copyOf(ids))
                .query((row, rowNumber) -> new ClaimRow(
                        row.getObject("id", UUID.class),
                        new Pair(
                                row.getObject("cause_event_id", UUID.class),
                                row.getObject("effect_event_id", UUID.class)),
                        row.getString("kind"),
                        row.getString("publisher"),
                        RelationClaimSideCheck.deferralReason(
                                        row.getString("attribution"),
                                        row.getString("attributed_to"),
                                        row.getString("cause_event_type"),
                                        argumentValues(row.getString("cause_arguments")))
                                .orElse(null),
                        row.getObject("article_id", UUID.class),
                        row.getTimestamp("published_at").toInstant()))
                .list()
                .stream()
                .map(this::withPostdatedCause)
                .toList();
        return claims.stream().collect(Collectors.groupingBy(ClaimRow::pair)).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> Derived.of(entry.getKey(), entry.getValue())));
    }

    /**
     * Defers a claim whose cause is known only from the claim's own article while an independent report of the
     * same kind of event, sharing a confirmed participant, starts after it (stage 6, benchmark N10).
     */
    private ClaimRow withPostdatedCause(ClaimRow claim) {
        if (claim.deferralReason() != null || claim.pair().isSelf()) {
            return claim;
        }
        var cause = claim.pair().cause();
        var causeArticles =
                jdbcClient.sql("""
                        SELECT DISTINCT run.article_id
                        FROM event_mention_assignments assignment
                        JOIN event_mentions mention ON mention.id = assignment.mention_id
                        JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                        WHERE assignment.event_id = :cause AND assignment.active
                        """).param("cause", cause).query(UUID.class).list();
        if (!causeArticles.stream().allMatch(claim.articleId()::equals)) {
            return claim;
        }
        var others = jdbcClient
                .sql("""
                        SELECT DISTINCT other.id
                        FROM events cause_event
                        JOIN events other ON other.canonical_type = cause_event.canonical_type
                                         AND other.id <> cause_event.id
                        JOIN event_mention_assignments assignment
                          ON assignment.event_id = other.id AND assignment.active
                        JOIN event_mentions mention ON mention.id = assignment.mention_id
                        JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                        JOIN articles article ON article.id = run.article_id
                        WHERE cause_event.id = :cause
                          AND jsonb_exists(cause_event.canonical_constraints, 'schemaVersion')
                          AND jsonb_exists(other.canonical_constraints, 'schemaVersion')
                          AND article.published_at >= :from AND article.published_at <= :to
                        """)
                .param("cause", cause)
                .param("from", Timestamp.from(claim.publishedAt().minus(Duration.ofDays(1))))
                .param("to", Timestamp.from(claim.publishedAt().plus(POSTDATED_SEARCH_WINDOW)))
                .query(UUID.class)
                .list();
        if (others.isEmpty()) {
            return claim;
        }
        var ids = new ArrayList<UUID>(others);
        ids.add(cause);
        var loaded = snapshots.findAllById(ids);
        var causeSnapshot = loaded.get(cause);
        if (causeSnapshot == null) {
            return claim;
        }
        return PostdatedCauseCheck.deferralReason(causeSnapshot, true, loaded.values())
                .map(reason -> new ClaimRow(
                        claim.claimId(),
                        claim.pair(),
                        claim.kind(),
                        claim.publisher(),
                        reason,
                        claim.articleId(),
                        claim.publishedAt()))
                .orElse(claim);
    }

    /**
     * Causes of existing links whose type matches a changed Event and whose articles were published shortly
     * before it: the changed Event may now contradict their date, so their links are derived again.
     */
    private Set<UUID> possiblyPostdatedCauses(Set<UUID> changed) {
        return Set.copyOf(jdbcClient
                .sql("""
                        SELECT DISTINCT link.cause_event_id
                        FROM event_relation_claim_links link
                        JOIN events cause_event ON cause_event.id = link.cause_event_id
                        JOIN events changed ON changed.id IN (:changed)
                                           AND changed.canonical_type = cause_event.canonical_type
                                           AND changed.id <> cause_event.id
                        WHERE link.status IN ('ACTIVE', 'DEFERRED')
                          AND EXISTS (
                              SELECT 1
                              FROM event_mention_assignments ca
                              JOIN event_mentions cm ON cm.id = ca.mention_id
                              JOIN event_extraction_runs cr ON cr.id = cm.extraction_run_id
                              JOIN articles cart ON cart.id = cr.article_id
                              JOIN event_mention_assignments xa ON xa.event_id = changed.id AND xa.active
                              JOIN event_mentions xm ON xm.id = xa.mention_id
                              JOIN event_extraction_runs xr ON xr.id = xm.extraction_run_id
                              JOIN articles xart ON xart.id = xr.article_id
                              WHERE ca.event_id = cause_event.id AND ca.active
                                AND xart.published_at >= cart.published_at - INTERVAL '1 day'
                                AND xart.published_at <= cart.published_at + INTERVAL '14 days'
                          )
                        """)
                .param("changed", List.copyOf(changed))
                .query(UUID.class)
                .list());
    }

    private List<String> argumentValues(String argumentsJson) {
        var values = new ArrayList<String>();
        objectMapper.readTree(argumentsJson).forEach(argument -> {
            var value = argument.path("value");
            if (value.isString()) {
                values.add(value.asString());
            }
        });
        return values;
    }

    private Map<Pair, StoredLink> existingLinks(Set<UUID> ids) {
        var links = new HashMap<Pair, StoredLink>();
        jdbcClient
                .sql("""
                        SELECT id, cause_event_id, effect_event_id, status, link_fingerprint, version
                        FROM event_relation_claim_links
                        WHERE cause_event_id IN (:ids) OR effect_event_id IN (:ids)
                        FOR UPDATE
                        """)
                .param("ids", List.copyOf(ids))
                .query((row, rowNumber) -> new StoredLink(
                        row.getObject("id", UUID.class),
                        new Pair(
                                row.getObject("cause_event_id", UUID.class),
                                row.getObject("effect_event_id", UUID.class)),
                        row.getString("status"),
                        row.getString("link_fingerprint"),
                        row.getLong("version")))
                .list()
                .forEach(link -> links.put(link.pair(), link));
        return links;
    }

    private void insert(Derived link, UUID correlationId, UUID causationId) {
        var id = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_relation_claim_links (
                            id, cause_event_id, effect_event_id, status, claim_ids, strongest_kind,
                            publisher_count, link_fingerprint, version, deferred_claims
                        ) VALUES (
                            :id, :cause, :effect, :status, CAST(:claimIds AS UUID[]), :strongestKind,
                            :publisherCount, :fingerprint, 1, CAST(:deferredClaims AS JSONB)
                        )
                        """)
                .param("id", id)
                .param("cause", link.pair().cause())
                .param("effect", link.pair().effect())
                .param("status", link.status())
                .param("claimIds", link.claimIdsLiteral())
                .param("strongestKind", link.strongestKind(), Types.VARCHAR)
                .param("publisherCount", link.publisherCount())
                .param("fingerprint", link.fingerprint())
                .param("deferredClaims", deferredClaimsJson(link))
                .update();
        telemetry.link(link.status());
        if (link.published()) {
            publish(id, link, 1, correlationId, causationId);
        }
    }

    private void write(StoredLink current, Derived link, UUID correlationId, UUID causationId) {
        var version = current.version() + 1;
        jdbcClient
                .sql("""
                        UPDATE event_relation_claim_links
                        SET status = :status,
                            claim_ids = CAST(:claimIds AS UUID[]),
                            strongest_kind = :strongestKind,
                            publisher_count = :publisherCount,
                            link_fingerprint = :fingerprint,
                            version = :version,
                            deferred_claims = CAST(:deferredClaims AS JSONB),
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :id
                        """)
                .param("id", current.id())
                .param("status", link.status())
                .param("claimIds", link.claimIdsLiteral())
                .param("strongestKind", link.strongestKind(), Types.VARCHAR)
                .param("publisherCount", link.publisherCount())
                .param("fingerprint", link.fingerprint())
                .param("version", version)
                .param("deferredClaims", deferredClaimsJson(link))
                .update();
        telemetry.link(link.status());
        if (link.published() || "ACTIVE".equals(current.status())) {
            publish(current.id(), link, version, correlationId, causationId);
        }
    }

    private String deferredClaimsJson(Derived link) {
        return objectMapper.writeValueAsString(link.deferred().stream()
                .map(claim -> Map.of("claimId", claim.claimId().toString(), "reason", claim.reason()))
                .toList());
    }

    private void publish(UUID linkId, Derived link, long version, UUID correlationId, UUID causationId) {
        if (link.pair().isSelf()) {
            return;
        }
        var active = "ACTIVE".equals(link.status());
        var status =
                active ? EventRelationClaimLinkChanged.Status.ACTIVE : EventRelationClaimLinkChanged.Status.REMOVED;
        // A link that stops being ACTIVE (removed, or deferred after a later contradicting report) is published as
        // REMOVED without claims, like any removal.
        var message = new EventRelationClaimLinkChanged(
                UUID.randomUUID(),
                linkId,
                link.pair().cause(),
                link.pair().effect(),
                version,
                status,
                active ? link.claimIds() : List.of(),
                active ? link.strongestKind() : null,
                active ? link.publisherCount() : 0,
                link.fingerprint(),
                correlationId,
                causationId,
                clock.instant(),
                EventRelationClaimLinkChanged.CURRENT_SCHEMA_VERSION);
        jdbcClient
                .sql("""
                        INSERT INTO outbox_events (
                            event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
                            partition_key, correlation_id, causation_id, schema_version, payload, status,
                            attempt_count, available_at, created_at
                        ) VALUES (
                            :messageId, :aggregateType, :linkId, :version, :eventType, :topic,
                            :partitionKey, :correlationId, :causationId, :schemaVersion, CAST(:payload AS JSONB),
                            'PENDING', 0, :createdAt, :createdAt
                        )
                        """)
                .param("messageId", message.messageId())
                .param("aggregateType", AGGREGATE_TYPE)
                .param("linkId", linkId)
                .param("version", version)
                .param("eventType", EventRelationClaimLinkChanged.EVENT_TYPE)
                .param("topic", EventRelationClaimLinkChanged.TOPIC)
                .param("partitionKey", link.pair().effect().toString())
                .param("correlationId", correlationId)
                .param("causationId", causationId)
                .param("schemaVersion", message.schemaVersion())
                .param("payload", objectMapper.writeValueAsString(message))
                .param("createdAt", message.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    record Pair(UUID cause, UUID effect) {
        boolean isSelf() {
            return cause.equals(effect);
        }
    }

    private record ClaimRow(
            UUID claimId,
            Pair pair,
            String kind,
            String publisher,
            String deferralReason,
            UUID articleId,
            Instant publishedAt) {}

    private record DeferredClaim(UUID claimId, String reason) {}

    private record StoredLink(UUID id, Pair pair, String status, String fingerprint, long version) {}

    /**
     * {@code claimIds} are the claims the link stands on: the usable ones, or for a DEFERRED link the
     * deferred ones. A SELF_PAIR keeps all claims, since it is never published either way.
     */
    private record Derived(
            Pair pair,
            String status,
            List<UUID> claimIds,
            String strongestKind,
            int publisherCount,
            String fingerprint,
            List<DeferredClaim> deferred) {

        static Derived of(Pair pair, List<ClaimRow> claims) {
            var usable = claims.stream()
                    .filter(claim -> claim.deferralReason() == null)
                    .toList();
            var deferred = pair.isSelf()
                    ? List.<DeferredClaim>of()
                    : claims.stream()
                            .filter(claim -> claim.deferralReason() != null)
                            .map(claim -> new DeferredClaim(claim.claimId(), claim.deferralReason()))
                            .distinct()
                            .sorted(Comparator.comparing(DeferredClaim::claimId))
                            .toList();
            var status = pair.isSelf() ? "SELF_PAIR" : usable.isEmpty() ? "DEFERRED" : "ACTIVE";
            var basis = pair.isSelf() || usable.isEmpty() ? claims : usable;
            var claimIds = List.copyOf(
                    new TreeSet<>(basis.stream().map(ClaimRow::claimId).toList()));
            var strongest = basis.stream().anyMatch(claim -> "EXPLICIT".equals(claim.kind())) ? "EXPLICIT" : "IMPLIED";
            var publishers = new HashSet<String>();
            basis.forEach(claim -> publishers.add(claim.publisher().strip().toLowerCase()));
            return new Derived(
                    pair,
                    status,
                    claimIds,
                    strongest,
                    publishers.size(),
                    fingerprint(status, claimIds, strongest, publishers.size(), deferred),
                    deferred);
        }

        static Derived removed(Pair pair) {
            return new Derived(
                    pair,
                    "REMOVED",
                    List.of(),
                    null,
                    0,
                    fingerprint("REMOVED", List.of(), null, 0, List.of()),
                    List.of());
        }

        /** Only ACTIVE and REMOVED links reach the outbox; REMOVED only after an ACTIVE one. */
        boolean published() {
            return "ACTIVE".equals(status);
        }

        String claimIdsLiteral() {
            return claimIds.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
        }

        /** Links without deferred claims keep the fingerprint they had before side binding. */
        private static String fingerprint(
                String status,
                List<UUID> claimIds,
                String strongestKind,
                int publishers,
                List<DeferredClaim> deferred) {
            var canonical = status + "|" + strongestKind + "|" + publishers + "|"
                    + claimIds.stream().map(UUID::toString).collect(Collectors.joining(","))
                    + (deferred.isEmpty()
                            ? ""
                            : "|deferred:"
                                    + deferred.stream()
                                            .map(claim -> claim.claimId() + "=" + claim.reason())
                                            .collect(Collectors.joining(",")));
            try {
                return HexFormat.of()
                        .formatHex(MessageDigest.getInstance("SHA-256")
                                .digest(canonical.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException exception) {
                throw new IllegalStateException("SHA-256 is unavailable", exception);
            }
        }
    }
}
