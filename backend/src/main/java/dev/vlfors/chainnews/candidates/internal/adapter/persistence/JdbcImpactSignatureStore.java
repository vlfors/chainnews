package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.generation.ImpactOntology;
import dev.vlfors.chainnews.candidates.internal.application.port.ImpactSignatureStore;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Class overlap uses a PostgreSQL array. Article text is not stored or compared here. */
@Repository
class JdbcImpactSignatureStore implements ImpactSignatureStore {
    private final JdbcClient jdbc;

    JdbcImpactSignatureStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<CausalSignature> exposure(UUID eventId) {
        return jdbc.sql("""
                SELECT event_id, generator_version, classes, direction, mechanisms, horizon, evidence_fingerprint
                FROM exposure_signatures WHERE event_id = :eventId
                """)
                .param("eventId", eventId)
                .query((row, number) -> read(row, CausalSignature.Role.EXPOSURE))
                .optional();
    }

    @Override
    public List<CausalSignature> overlapping(CausalSignature exposure, int limit) {
        return jdbc.sql("""
                SELECT signature.event_id, signature.generator_version, signature.classes,
                       signature.direction, signature.mechanisms, signature.horizon,
                       signature.evidence_fingerprint,
                       cardinality(ARRAY(
                           SELECT unnest(signature.classes)
                           INTERSECT SELECT unnest(string_to_array(:classes, :separator))
                       )) AS overlap_count
                FROM impact_signatures signature
                LEFT JOIN candidate_event_facts source ON source.event_id = signature.event_id
                LEFT JOIN candidate_event_facts target ON target.event_id = :targetId
                WHERE signature.event_id <> :targetId
                  AND signature.generator_version = :generator
                  AND signature.classes && string_to_array(:classes, :separator)
                ORDER BY overlap_count DESC,
                         CASE
                           WHEN source.time_start IS NULL OR target.time_start IS NULL THEN 1
                           WHEN source.time_start <= target.time_start THEN 0
                           ELSE 2
                         END,
                         ABS(EXTRACT(EPOCH FROM (target.time_start - source.time_start))) ASC NULLS LAST,
                         signature.event_id
                LIMIT :limit
                """)
                .param("targetId", exposure.eventId())
                .param("generator", exposure.generatorVersion())
                .param("classes", String.join("\u001f", exposure.classes()))
                .param("separator", "\u001f")
                .param("limit", limit)
                .query((row, number) -> read(row, CausalSignature.Role.IMPACT))
                .list();
    }

    @Override
    public void save(CausalSignature signature) {
        var table = signature.role() == CausalSignature.Role.IMPACT ? "impact_signatures" : "exposure_signatures";
        jdbc.sql("""
                INSERT INTO %s (event_id, generator_version, classes, direction, mechanisms, horizon,
                    evidence_fingerprint, signature_fingerprint, generated_at)
                VALUES (:eventId, :generator, string_to_array(:classes, :separator), :direction,
                    CASE WHEN :mechanisms = '' THEN ARRAY[]::text[] ELSE string_to_array(:mechanisms, :separator) END,
                    :horizon, :evidence, :signature, :at)
                ON CONFLICT (event_id) DO UPDATE SET
                    generator_version = EXCLUDED.generator_version, classes = EXCLUDED.classes,
                    direction = EXCLUDED.direction, mechanisms = EXCLUDED.mechanisms, horizon = EXCLUDED.horizon,
                    evidence_fingerprint = EXCLUDED.evidence_fingerprint,
                    signature_fingerprint = EXCLUDED.signature_fingerprint, generated_at = EXCLUDED.generated_at
                """.formatted(table))
                .param("eventId", signature.eventId())
                .param("generator", signature.generatorVersion())
                .param("classes", String.join("\u001f", signature.classes()))
                .param("mechanisms", String.join("\u001f", signature.mechanisms()))
                .param("separator", "\u001f")
                .param("direction", signature.direction())
                .param("horizon", signature.horizon())
                .param("evidence", signature.evidenceFingerprint())
                .param("signature", signature.fingerprint().value())
                .param("at", OffsetDateTime.now(ZoneOffset.UTC))
                .update();
    }

    @Override
    public void enqueue(UUID eventId, CausalSignature.Role role, String factsFingerprint) {
        jdbc.sql("""
                INSERT INTO impact_signature_jobs (event_id, role, facts_fingerprint, status, attempt_count, available_at)
                VALUES (:eventId, :role, :fingerprint, 'PENDING', 0, CURRENT_TIMESTAMP)
                ON CONFLICT (event_id, role) DO UPDATE SET
                    facts_fingerprint = EXCLUDED.facts_fingerprint, status = 'PENDING',
                    available_at = CURRENT_TIMESTAMP
                    WHERE impact_signature_jobs.facts_fingerprint IS DISTINCT FROM EXCLUDED.facts_fingerprint
                       OR impact_signature_jobs.status IN ('PENDING', 'RETRY')
                """)
                .param("eventId", eventId)
                .param("role", role.name())
                .param("fingerprint", ImpactOntology.jobFingerprint(factsFingerprint))
                .update();
    }

    @Override
    public List<ImpactSignatureStore.Job> claim(int limit) {
        var jobs = jdbc.sql("""
                SELECT event_id, role, facts_fingerprint, attempt_count FROM impact_signature_jobs
                WHERE status IN ('PENDING', 'RETRY') AND available_at <= CURRENT_TIMESTAMP
                ORDER BY available_at
                LIMIT :limit
                FOR UPDATE SKIP LOCKED
                """)
                .param("limit", limit)
                .query((row, number) -> new ImpactSignatureStore.Job(
                        row.getObject("event_id", UUID.class),
                        CausalSignature.Role.valueOf(row.getString("role")),
                        row.getString("facts_fingerprint").strip(),
                        row.getInt("attempt_count") + 1))
                .list();
        for (var job : jobs) {
            jdbc.sql("""
                    UPDATE impact_signature_jobs
                    SET available_at = CURRENT_TIMESTAMP + INTERVAL '5 minutes', attempt_count = attempt_count + 1
                    WHERE event_id = :eventId AND role = :role AND facts_fingerprint = :fingerprint
                    """)
                    .param("eventId", job.eventId())
                    .param("role", job.role().name())
                    .param("fingerprint", job.factsFingerprint())
                    .update();
        }
        return jobs;
    }

    @Override
    public boolean complete(UUID eventId, CausalSignature.Role role, String factsFingerprint) {
        return finish(eventId, role, factsFingerprint, "SUCCESS");
    }

    @Override
    public boolean finish(UUID eventId, CausalSignature.Role role, String factsFingerprint, String status) {
        if (!Set.of("SUCCESS", "RETRY", "FAILED", "BUDGET_BLOCKED").contains(status)) {
            throw new IllegalArgumentException("signature job status must be a terminal or retry outcome");
        }
        return jdbc.sql("""
                UPDATE impact_signature_jobs
                SET status = :status,
                    available_at = CASE WHEN :status = 'RETRY'
                        THEN CURRENT_TIMESTAMP + INTERVAL '5 minutes' ELSE available_at END
                WHERE event_id = :eventId AND role = :role AND facts_fingerprint = :fingerprint
                  AND status IN ('PENDING', 'RETRY')
                """)
                        .param("eventId", eventId)
                        .param("role", role.name())
                        .param("fingerprint", factsFingerprint)
                        .param("status", status)
                        .update()
                == 1;
    }

    @Override
    public List<UUID> exposureTargets(CausalSignature impact, int limit) {
        return jdbc.sql("""
                SELECT signature.event_id
                FROM exposure_signatures signature
                LEFT JOIN candidate_event_facts source ON source.event_id = :sourceId
                LEFT JOIN candidate_event_facts target ON target.event_id = signature.event_id
                WHERE signature.event_id <> :sourceId
                  AND signature.generator_version = :generator
                  AND signature.classes && string_to_array(:classes, :separator)
                ORDER BY cardinality(ARRAY(
                           SELECT unnest(signature.classes)
                           INTERSECT SELECT unnest(string_to_array(:classes, :separator))
                         )) DESC,
                         CASE
                           WHEN source.time_start IS NULL OR target.time_start IS NULL THEN 1
                           WHEN target.time_start >= source.time_start THEN 0
                           ELSE 2
                         END,
                         ABS(EXTRACT(EPOCH FROM (target.time_start - source.time_start))) ASC NULLS LAST,
                         signature.event_id
                LIMIT :limit
                """)
                .param("sourceId", impact.eventId())
                .param("generator", impact.generatorVersion())
                .param("classes", String.join("\u001f", impact.classes()))
                .param("separator", "\u001f")
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    private static CausalSignature read(ResultSet row, CausalSignature.Role role) throws SQLException {
        return new CausalSignature(
                row.getObject("event_id", UUID.class),
                role,
                row.getString("generator_version"),
                Arrays.asList((String[]) row.getArray("classes").getArray()),
                row.getString("direction"),
                Arrays.asList((String[]) row.getArray("mechanisms").getArray()),
                row.getString("horizon"),
                row.getString("evidence_fingerprint"));
    }
}
