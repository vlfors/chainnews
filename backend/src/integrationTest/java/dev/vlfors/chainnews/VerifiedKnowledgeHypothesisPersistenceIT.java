package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.application.port.KnowledgeHypothesisLedger;
import dev.vlfors.chainnews.events.knowledgehypotheses.KnowledgeHypothesis;
import dev.vlfors.chainnews.events.knowledgehypotheses.VerifiedKnowledgeReader;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "chainnews.events.knowledge-hypotheses-enabled=true")
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class VerifiedKnowledgeHypothesisPersistenceIT {
    @Autowired
    private KnowledgeHypothesisLedger ledger;

    @Autowired
    private VerifiedKnowledgeReader verified;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void verifiesRetriesCorrectsAndNeverLeaksUnverifiedKnowledgeIntoSourceOrCausalTables() {
        var baselineMentions = count("event_mentions");
        var baselineEvents = count("events");
        var baselineRelations = count("event_relations");
        var subjectId = UUID.randomUUID();
        var correlationId = UUID.randomUUID();
        var t0 = Instant.parse("2026-11-17T10:00:00Z");
        var proposal =
                proposal(UUID.randomUUID(), subjectId, KnowledgeHypothesis.RelationType.LOCATED_IN, "Rotterdam", t0);

        assertThat(ledger.append(proposal, correlationId, null))
                .isEqualTo(KnowledgeHypothesisLedger.AppendOutcome.APPLIED);
        assertThat(ledger.append(proposal, correlationId, null))
                .isEqualTo(KnowledgeHypothesisLedger.AppendOutcome.UNCHANGED);
        assertThat(verified.findVerified(KnowledgeHypothesis.SubjectKind.ENTITY, subjectId))
                .isEmpty();
        assertThat(ledger.append(proposal.queue(t0.plusSeconds(1)), correlationId, null))
                .isEqualTo(KnowledgeHypothesisLedger.AppendOutcome.APPLIED);

        var first = ledger.claim(t0.plusSeconds(2), Duration.ofMinutes(1)).orElseThrow();
        ledger.retry(first, "CATALOG_TIMEOUT", t0.plusSeconds(32));
        assertThat(ledger.find(proposal.hypothesisId()).orElseThrow().status())
                .isEqualTo(KnowledgeHypothesis.Status.QUEUED);
        assertThat(jdbc.sql("SELECT attempt_count FROM knowledge_hypothesis_work WHERE hypothesis_id=:id")
                        .param("id", proposal.hypothesisId())
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);

        var second = ledger.claim(t0.plusSeconds(33), Duration.ofMinutes(1)).orElseThrow();
        assertThat(ledger.resolve(
                        second,
                        KnowledgeHypothesis.Status.VERIFIED,
                        provenance("Rotterdam"),
                        t0.plusSeconds(34),
                        correlationId))
                .isEqualTo(KnowledgeHypothesisLedger.AppendOutcome.APPLIED);
        assertThat(verified.findVerified(KnowledgeHypothesis.SubjectKind.ENTITY, subjectId))
                .singleElement()
                .extracting(KnowledgeHypothesis::relationType)
                .isEqualTo(KnowledgeHypothesis.RelationType.LOCATED_IN);

        var terminal = ledger.find(proposal.hypothesisId()).orElseThrow();
        var correction =
                terminal.correct("Amsterdam", null, "c".repeat(64), "verify corrected port city", t0.plusSeconds(35));
        assertThat(ledger.append(correction, correlationId, null))
                .isEqualTo(KnowledgeHypothesisLedger.AppendOutcome.APPLIED);
        assertThat(verified.findVerified(KnowledgeHypothesis.SubjectKind.ENTITY, subjectId))
                .isEmpty();
        ledger.append(correction.queue(t0.plusSeconds(36)), correlationId, null);
        var correctionClaim =
                ledger.claim(t0.plusSeconds(37), Duration.ofMinutes(1)).orElseThrow();
        ledger.resolve(
                correctionClaim,
                KnowledgeHypothesis.Status.REFUTED,
                provenance(null),
                t0.plusSeconds(38),
                correlationId);
        assertThat(verified.findVerified(KnowledgeHypothesis.SubjectKind.ENTITY, subjectId))
                .isEmpty();

        var ambiguous = proposal(
                UUID.randomUUID(),
                subjectId,
                KnowledgeHypothesis.RelationType.OPERATED_BY,
                "Port Authority",
                t0.plusSeconds(40));
        ledger.append(ambiguous, correlationId, null);
        ledger.append(ambiguous.queue(t0.plusSeconds(41)), correlationId, null);
        var ambiguousClaim =
                ledger.claim(t0.plusSeconds(42), Duration.ofMinutes(1)).orElseThrow();
        ledger.resolve(
                ambiguousClaim,
                KnowledgeHypothesis.Status.AMBIGUOUS,
                provenance(null),
                t0.plusSeconds(43),
                correlationId);
        assertThat(verified.findVerified(KnowledgeHypothesis.SubjectKind.ENTITY, subjectId))
                .isEmpty();

        assertThat(count("event_mentions")).isEqualTo(baselineMentions);
        assertThat(count("events")).isEqualTo(baselineEvents);
        assertThat(count("event_relations")).isEqualTo(baselineRelations);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM outbox_events
                WHERE aggregate_type='KNOWLEDGE_HYPOTHESIS' AND correlation_id=:correlation
                """)
                        .param("correlation", correlationId)
                        .query(Long.class)
                        .single())
                .isEqualTo(9);
        assertThat(jdbc.sql("""
                SELECT resolved.causation_id=queued.event_id
                FROM outbox_events resolved JOIN outbox_events queued
                  ON queued.aggregate_id=resolved.aggregate_id AND queued.aggregate_version=2
                WHERE resolved.aggregate_id=:id AND resolved.aggregate_version=3
                """)
                        .param("id", proposal.hypothesisId())
                        .query(Boolean.class)
                        .single())
                .isTrue();
    }

    private static KnowledgeHypothesis proposal(
            UUID id, UUID subjectId, KnowledgeHypothesis.RelationType relation, String object, Instant at) {
        return KnowledgeHypothesis.proposed(
                id,
                KnowledgeHypothesis.SubjectKind.ENTITY,
                subjectId,
                "Port Alpha",
                relation,
                object,
                null,
                KnowledgeHypothesis.Origin.MODEL_SUGGESTED,
                "scripted-model",
                "knowledge-v1",
                "a".repeat(64),
                "verify against an authoritative port registry",
                at);
    }

    private static KnowledgeHypothesis.Verification provenance(String matched) {
        return new KnowledgeHypothesis.Verification(
                "PORT_AUTHORITY_CATALOG",
                "record-42",
                "https://catalog.invalid/record-42",
                "b".repeat(64),
                Instant.parse("2026-11-17T09:00:00Z"),
                null,
                null,
                matched,
                null);
    }

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }
}
