package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.entity.CanonicalEntityType;
import dev.vlfors.chainnews.events.internal.application.entity.EntityNameMatchKind;
import dev.vlfors.chainnews.events.internal.application.entity.EntityNameNormalizer;
import dev.vlfors.chainnews.events.internal.application.entity.EntityNameVariant;
import dev.vlfors.chainnews.events.internal.application.entity.EntityResolutionCandidate;
import dev.vlfors.chainnews.events.internal.application.entity.EntityResolutionReason;
import dev.vlfors.chainnews.events.internal.application.entity.EntityResolutionStatus;
import dev.vlfors.chainnews.events.internal.application.entity.MentionEntityResolution;
import dev.vlfors.chainnews.events.internal.application.entity.MentionEntityResolutionBatch;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEntityRegistry;
import dev.vlfors.chainnews.events.internal.application.port.EntityResolutionStore;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEventChangePublisher;
import dev.vlfors.chainnews.events.internal.application.event.CanonicalEventChanged;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.time.Clock;

@Repository
class JdbcEntityResolutionStore implements EntityResolutionStore, CanonicalEntityRegistry {

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final CanonicalEventChangePublisher eventChangePublisher;
    private final Clock clock;

    JdbcEntityResolutionStore(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            CanonicalEventChangePublisher eventChangePublisher,
            Clock clock) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.eventChangePublisher = eventChangePublisher;
        this.clock = clock;
    }

    @Override
    public Optional<MentionEntityResolutionBatch> findCompleted(UUID mentionId, String algorithmVersion) {
        return jdbcClient
                .sql("""
                        SELECT id
                        FROM mention_entity_resolution_runs
                        WHERE mention_id = :mentionId
                          AND algorithm_version = :algorithmVersion
                          AND status = 'COMPLETED'
                        """)
                .param("mentionId", mentionId)
                .param("algorithmVersion", algorithmVersion)
                .query(UUID.class)
                .optional()
                .map(runId ->
                        new MentionEntityResolutionBatch(runId, mentionId, algorithmVersion, findResolutions(runId)));
    }

    @Override
    public List<EntityNameVariant> findExactNameVariants(String normalizedName) {
        return findNameVariants("""
                WHERE normalized_name = :normalizedName
                """, normalizedName, null);
    }

    @Override
    public Optional<UUID> findProvisionalByNames(CanonicalEntityType type, List<String> normalizedNames) {
        if (normalizedNames.isEmpty()) {
            return Optional.empty();
        }
        return jdbcClient
                .sql("""
                        SELECT id FROM entities
                        WHERE status = 'PROVISIONAL' AND entity_type = :type AND normalized_name IN (:names)
                        ORDER BY (normalized_name = :exact) DESC, created_at, id
                        LIMIT 1
                        """)
                .param("type", type.name())
                .param("names", normalizedNames)
                .param("exact", normalizedNames.getFirst())
                .query(UUID.class)
                .optional();
    }

    @Override
    public List<EntityNameVariant> findIdentifierVariants(String scheme, String venue, String value) {
        return jdbcClient
                .sql("""
                        SELECT e.id, e.entity_type, e.canonical_name, i.value
                        FROM entity_identifiers i
                        JOIN entities e ON e.id = i.entity_id
                        WHERE e.status = 'CANONICAL' AND i.scheme = :scheme AND i.value = :value
                          AND (CAST(:venue AS TEXT) IS NULL OR i.venue = :venue)
                        ORDER BY e.id
                        """)
                .param("scheme", scheme)
                .param("value", value)
                .param("venue", venue, Types.VARCHAR)
                .query((row, rowNumber) -> new EntityNameVariant(
                        row.getObject("id", UUID.class),
                        CanonicalEntityType.valueOf(row.getString("entity_type")),
                        row.getString("canonical_name"),
                        row.getString("value"),
                        EntityNameMatchKind.IDENTIFIER))
                .list();
    }

    @Override
    public List<EntityNameVariant> findConfirmedNameVariants(int limit) {
        return findNameVariants("""
                ORDER BY entity_id, match_kind, normalized_name
                LIMIT :limit
                """, null, limit);
    }

    private List<EntityNameVariant> findNameVariants(String suffix, String normalizedName, Integer limit) {
        var query = jdbcClient.sql("""
                        SELECT entity_id,
                               entity_type,
                               canonical_name,
                               normalized_name,
                               match_kind
                        FROM (
                            SELECT e.id AS entity_id,
                                   e.entity_type,
                                   e.canonical_name,
                                   e.normalized_name,
                                   'CANONICAL_NAME' AS match_kind
                            FROM entities e
                            WHERE e.status = 'CANONICAL'
                            UNION ALL
                            SELECT e.id AS entity_id,
                                   e.entity_type,
                                   e.canonical_name,
                                   a.normalized_alias AS normalized_name,
                                   'CONFIRMED_ALIAS' AS match_kind
                            FROM entity_aliases a
                            JOIN entities e ON e.id = a.entity_id
                            WHERE e.status = 'CANONICAL'
                              AND a.status = 'CONFIRMED'
                        ) names
                        """ + suffix);
        if (normalizedName != null) {
            query = query.param("normalizedName", normalizedName);
        }
        if (limit != null) {
            query = query.param("limit", limit);
        }
        return query.query((row, rowNumber) -> new EntityNameVariant(
                        row.getObject("entity_id", UUID.class),
                        CanonicalEntityType.valueOf(row.getString("entity_type")),
                        row.getString("canonical_name"),
                        row.getString("normalized_name"),
                        EntityNameMatchKind.valueOf(row.getString("match_kind"))))
                .list();
    }

    @Override
    public UUID getOrCreateProvisional(
            UUID requestedId, CanonicalEntityType entityType, String sourceName, String normalizedName) {
        return jdbcClient
                .sql("""
                        INSERT INTO entities (
                            id,
                            entity_type,
                            canonical_name,
                            normalized_name,
                            status,
                            normalization_version
                        )
                        VALUES (
                            :id,
                            :entityType,
                            :canonicalName,
                            :normalizedName,
                            'PROVISIONAL',
                            :normalizationVersion
                        )
                        ON CONFLICT (entity_type, normalized_name)
                        DO UPDATE SET updated_at = entities.updated_at
                        RETURNING id
                        """)
                .param("id", requestedId)
                .param("entityType", entityType.name())
                .param("canonicalName", sourceName)
                .param("normalizedName", normalizedName)
                .param("normalizationVersion", EntityNameNormalizer.VERSION)
                .query(UUID.class)
                .single();
    }

    @Override
    @Transactional
    public void save(MentionEntityResolutionBatch batch) {
        jdbcClient
                .sql("""
                        INSERT INTO mention_entity_resolution_runs (
                            id,
                            mention_id,
                            algorithm_version,
                            status
                        )
                        VALUES (:id, :mentionId, :algorithmVersion, 'COMPLETED')
                        """)
                .param("id", batch.runId())
                .param("mentionId", batch.mentionId())
                .param("algorithmVersion", batch.algorithmVersion())
                .update();
        for (var resolution : batch.resolutions()) {
            saveResolution(batch.runId(), resolution);
        }
    }

    @Override
    @Transactional
    public UUID register(
            UUID requestedId,
            CanonicalEntityType entityType,
            String canonicalName,
            String normalizedCanonicalName,
            Map<String, String> confirmedAliases) {
        var wasProvisional = jdbcClient
                .sql("""
                        SELECT status FROM entities
                        WHERE entity_type = :entityType AND normalized_name = :normalizedName
                        FOR UPDATE
                        """)
                .param("entityType", entityType.name())
                .param("normalizedName", normalizedCanonicalName)
                .query(String.class)
                .optional()
                .filter("PROVISIONAL"::equals)
                .isPresent();
        var entityId = jdbcClient
                .sql("""
                        INSERT INTO entities (
                            id,
                            entity_type,
                            canonical_name,
                            normalized_name,
                            status,
                            normalization_version
                        )
                        VALUES (
                            :id,
                            :entityType,
                            :canonicalName,
                            :normalizedName,
                            'CANONICAL',
                            :normalizationVersion
                        )
                        ON CONFLICT (entity_type, normalized_name)
                        DO UPDATE SET canonical_name = EXCLUDED.canonical_name,
                                      status = 'CANONICAL',
                                      normalization_version = EXCLUDED.normalization_version,
                                      updated_at = CURRENT_TIMESTAMP
                        RETURNING id
                        """)
                .param("id", requestedId)
                .param("entityType", entityType.name())
                .param("canonicalName", canonicalName)
                .param("normalizedName", normalizedCanonicalName)
                .param("normalizationVersion", EntityNameNormalizer.VERSION)
                .query(UUID.class)
                .single();
        confirmedAliases.forEach((alias, normalizedAlias) -> jdbcClient
                .sql("""
                                INSERT INTO entity_aliases (
                                    id,
                                    entity_id,
                                    alias,
                                    normalized_alias,
                                    status,
                                    normalization_version
                                )
                                VALUES (
                                    :id,
                                    :entityId,
                                    :alias,
                                    :normalizedAlias,
                                    'CONFIRMED',
                                    :normalizationVersion
                                )
                                ON CONFLICT (entity_id, normalized_alias)
                                DO UPDATE SET alias = EXCLUDED.alias,
                                              status = 'CONFIRMED',
                                              normalization_version = EXCLUDED.normalization_version
                                """)
                .param("id", UUID.randomUUID())
                .param("entityId", entityId)
                .param("alias", alias)
                .param("normalizedAlias", normalizedAlias)
                .param("normalizationVersion", EntityNameNormalizer.VERSION)
                .update());
        if (wasProvisional) {
            promoteAffectedEvents(entityId);
        }
        return entityId;
    }

    private void promoteAffectedEvents(UUID entityId) {
        var affected = jdbcClient
                .sql("""
                SELECT id, membership_version
                FROM events
                WHERE jsonb_exists(
                    canonical_constraints #> '{identities,provisionalEntityIds}',
                    :entityId
                )
                ORDER BY id
                FOR UPDATE
                """)
                .param("entityId", entityId.toString())
                .query((row, number) ->
                        new AffectedEvent(row.getObject("id", UUID.class), row.getLong("membership_version")))
                .list();
        for (var event : affected) {
            jdbcClient
                    .sql("""
                    WITH remaining AS (
                        SELECT COALESCE(jsonb_agg(item), '[]'::jsonb) AS ids
                        FROM jsonb_array_elements(
                            (SELECT canonical_constraints #> '{identities,provisionalEntityIds}'
                             FROM events WHERE id = :eventId)
                        ) item
                        WHERE item #>> '{}' <> :entityId
                    )
                    UPDATE events SET
                        canonical_constraints = jsonb_set(
                            canonical_constraints, '{identities,provisionalEntityIds}',
                            (SELECT ids FROM remaining), TRUE
                        ),
                        identity_status = CASE
                            WHEN canonical_type IS NULL THEN 'PROVISIONAL'
                            WHEN jsonb_array_length((SELECT ids FROM remaining)) = 0 THEN 'CONFIRMED'
                            ELSE 'PROVISIONAL'
                        END,
                        updated_at = CURRENT_TIMESTAMP
                    WHERE id = :eventId
                    """)
                    .param("eventId", event.eventId())
                    .param("entityId", entityId.toString())
                    .update();
            jdbcClient.sql("""
                    INSERT INTO event_constraint_snapshots (
                        event_id, snapshot_version, membership_version, canonical_type,
                        raw_type_label, classification_state, classification_version,
                        canonical_constraints, consistency_status, lifecycle_status,
                        resolution_decision_id
                    )
                    SELECT event.id,
                           (SELECT COALESCE(MAX(snapshot_version), 0) + 1
                           FROM event_constraint_snapshots WHERE event_id = event.id),
                           event.membership_version, event.canonical_type,
                           event.raw_type_label, event.classification_state, event.classification_version,
                           event.canonical_constraints, event.consistency_status,
                           event.lifecycle_status, NULL
                    FROM events event WHERE event.id = :eventId
                    """).param("eventId", event.eventId()).update();
            var traceId = UUID.randomUUID();
            eventChangePublisher.publishCandidateFacts(new CanonicalEventChanged(
                    UUID.randomUUID(),
                    event.eventId(),
                    event.membershipVersion(),
                    traceId,
                    traceId,
                    clock.instant(),
                    CanonicalEventChanged.CURRENT_SCHEMA_VERSION));
        }
    }

    private record AffectedEvent(UUID eventId, long membershipVersion) {}

    private List<MentionEntityResolution> findResolutions(UUID runId) {
        var stored = jdbcClient
                .sql("""
                        SELECT id,
                               argument_index,
                               role,
                               source_name,
                               normalized_name,
                               status,
                               selected_entity_id,
                               confidence,
                               reason_codes::text AS reason_codes
                        FROM mention_entity_resolutions
                        WHERE run_id = :runId
                        ORDER BY argument_index
                        """)
                .param("runId", runId)
                .query((row, rowNumber) -> new StoredResolution(
                        row.getObject("id", UUID.class),
                        row.getInt("argument_index"),
                        EventArgumentRole.valueOf(row.getString("role")),
                        row.getString("source_name"),
                        row.getString("normalized_name"),
                        EntityResolutionStatus.valueOf(row.getString("status")),
                        Optional.ofNullable(row.getObject("selected_entity_id", UUID.class)),
                        row.getDouble("confidence"),
                        readReasons(row.getString("reason_codes"))))
                .list();
        return stored.stream()
                .map(resolution -> new MentionEntityResolution(
                        resolution.argumentIndex(),
                        resolution.role(),
                        resolution.sourceName(),
                        resolution.normalizedName(),
                        resolution.status(),
                        resolution.selectedEntityId(),
                        resolution.confidence(),
                        resolution.reasonCodes(),
                        findCandidates(resolution.id())))
                .toList();
    }

    private List<EntityResolutionCandidate> findCandidates(UUID resolutionId) {
        return jdbcClient
                .sql("""
                        SELECT c.entity_id,
                               e.entity_type,
                               e.canonical_name,
                               c.confidence,
                               c.match_kind,
                               c.reason_codes::text AS reason_codes
                        FROM mention_entity_resolution_candidates c
                        JOIN entities e ON e.id = c.entity_id
                        WHERE c.resolution_id = :resolutionId
                        ORDER BY c.rank
                        """)
                .param("resolutionId", resolutionId)
                .query((row, rowNumber) -> new EntityResolutionCandidate(
                        row.getObject("entity_id", UUID.class),
                        CanonicalEntityType.valueOf(row.getString("entity_type")),
                        row.getString("canonical_name"),
                        row.getDouble("confidence"),
                        EntityNameMatchKind.valueOf(row.getString("match_kind")),
                        readReasons(row.getString("reason_codes"))))
                .list();
    }

    private void saveResolution(UUID runId, MentionEntityResolution resolution) {
        var resolutionId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO mention_entity_resolutions (
                            id,
                            run_id,
                            argument_index,
                            role,
                            source_name,
                            normalized_name,
                            status,
                            selected_entity_id,
                            confidence,
                            reason_codes,
                            method,
                            evidence
                        )
                        VALUES (
                            :id,
                            :runId,
                            :argumentIndex,
                            :role,
                            :sourceName,
                            :normalizedName,
                            :status,
                            :selectedEntityId,
                            :confidence,
                            CAST(:reasonCodes AS JSONB),
                            :method,
                            CAST(:evidence AS JSONB)
                        )
                        """)
                .param("id", resolutionId)
                .param("runId", runId)
                .param("argumentIndex", resolution.argumentIndex())
                .param("role", resolution.role().name())
                .param("sourceName", resolution.sourceName())
                .param("normalizedName", resolution.normalizedName())
                .param("status", resolution.status().name())
                .param("selectedEntityId", resolution.selectedEntityId().orElse(null), Types.OTHER)
                .param("confidence", resolution.confidence())
                .param("reasonCodes", json(resolution.reasonCodes()))
                .param("method", resolution.method().name())
                .param("evidence", evidenceJson(resolution.evidence()), Types.VARCHAR)
                .update();
        for (int index = 0; index < resolution.candidates().size(); index++) {
            saveCandidate(resolutionId, index + 1, resolution.candidates().get(index));
        }
    }

    private void saveCandidate(UUID resolutionId, int rank, EntityResolutionCandidate candidate) {
        jdbcClient
                .sql("""
                        INSERT INTO mention_entity_resolution_candidates (
                            resolution_id,
                            entity_id,
                            rank,
                            confidence,
                            match_kind,
                            reason_codes
                        )
                        VALUES (
                            :resolutionId,
                            :entityId,
                            :rank,
                            :confidence,
                            :matchKind,
                            CAST(:reasonCodes AS JSONB)
                        )
                        """)
                .param("resolutionId", resolutionId)
                .param("entityId", candidate.entityId())
                .param("rank", rank)
                .param("confidence", candidate.confidence())
                .param("matchKind", candidate.matchKind().name())
                .param("reasonCodes", json(candidate.reasonCodes()))
                .update();
    }

    private List<EntityResolutionReason> readReasons(String json) {
        return List.of(objectMapper.readValue(json, EntityResolutionReason[].class));
    }

    /** Fragment the argument was read from (REL-35): offsets and a quote of at most 400 characters. */
    private String evidenceJson(EvidenceReference evidence) {
        if (evidence == null) {
            return null;
        }
        var quote = evidence.text().length() > 400 ? evidence.text().substring(0, 400) : evidence.text();
        return json(Map.of("startOffset", evidence.startOffset(), "endOffset", evidence.endOffset(), "quote", quote));
    }

    private String json(Object value) {
        return objectMapper.valueToTree(value).toString();
    }

    private record StoredResolution(
            UUID id,
            int argumentIndex,
            EventArgumentRole role,
            String sourceName,
            String normalizedName,
            EntityResolutionStatus status,
            Optional<UUID> selectedEntityId,
            double confidence,
            List<EntityResolutionReason> reasonCodes) {}
}
