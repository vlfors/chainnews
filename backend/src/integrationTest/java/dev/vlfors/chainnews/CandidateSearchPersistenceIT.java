package dev.vlfors.chainnews;

import dev.vlfors.chainnews.candidates.internal.adapter.persistence.CandidateAuditRetention;
import dev.vlfors.chainnews.candidates.internal.adapter.persistence.CandidateFactsContractException;
import dev.vlfors.chainnews.candidates.internal.application.generation.GenerateCandidateTarget;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateClaimLinkStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePendingPropositionStore;
import dev.vlfors.chainnews.candidates.internal.application.port.ImpactSignatureStore;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePendingPropositionStore.PendingBinding;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateDirtyTargetStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateEventFactsStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePoolReader;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEntityRole;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;
import dev.vlfors.chainnews.candidates.internal.application.generation.ImpactOntology;
import dev.vlfors.chainnews.causality.internal.adapter.messaging.TargetSetMapper;
import dev.vlfors.chainnews.causality.internal.application.analysis.GroupOrigin;
import dev.vlfors.chainnews.causality.internal.application.analysis.RegisterCandidateInput;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import dev.vlfors.chainnews.candidates.targetrefresh.CandidateTargetRefresh;
import dev.vlfors.chainnews.candidates.targetsets.ActiveCandidateTargetSetReader;
import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSet;
import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSetPair;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "chainnews.candidates.worker-delay=PT1H")
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CandidateSearchPersistenceIT {
    private static final UUID ANCHOR = new UUID(0, 8_001);
    private static final String POLICY_KEY = "ab".repeat(32);
    private final CandidateEventFactsStore factsStore;
    private final CandidateDirtyTargetStore dirtyTargets;
    private final CandidatePoolReader poolReader;
    private final CandidateAuditRetention retention;
    private final GenerateCandidateTarget generator;
    private final TransactionTemplate transactions;
    private final JdbcClient jdbc;
    private final ApplicationContext context;

    @Autowired
    private CandidatePendingPropositionStore pendingPropositions;

    @Autowired
    private ImpactSignatureStore impactSignatures;

    @Autowired
    private CandidateTargetRefresh targetRefresh;

    @Autowired
    CandidateSearchPersistenceIT(
            CandidateEventFactsStore factsStore,
            CandidateDirtyTargetStore dirtyTargets,
            CandidatePoolReader poolReader,
            CandidateAuditRetention retention,
            GenerateCandidateTarget generator,
            TransactionTemplate transactions,
            JdbcClient jdbc,
            ApplicationContext context) {
        this.factsStore = factsStore;
        this.dirtyTargets = dirtyTargets;
        this.poolReader = poolReader;
        this.retention = retention;
        this.generator = generator;
        this.transactions = transactions;
        this.jdbc = jdbc;
        this.context = context;
    }

    @Test
    void aSignatureJobStopsAfterFailureAndAStaleFingerprintDoesNotCloseTheNewJob() {
        var eventId = UUID.randomUUID();
        var fingerprint = "ab".repeat(32);
        impactSignatures.enqueue(eventId, CausalSignature.Role.IMPACT, fingerprint);
        var stored = jobFingerprint(eventId);
        assertThat(impactSignatures.finish(eventId, CausalSignature.Role.IMPACT, stored, "FAILED"))
                .isTrue();
        assertThat(jobStatus(eventId)).isEqualTo("FAILED");
        assertThat(impactSignatures.finish(eventId, CausalSignature.Role.IMPACT, stored, "RETRY"))
                .isFalse();

        var live = UUID.randomUUID();
        impactSignatures.enqueue(live, CausalSignature.Role.IMPACT, fingerprint);
        assertThat(impactSignatures.finish(live, CausalSignature.Role.IMPACT, "c".repeat(64), "FAILED"))
                .isFalse();
        assertThat(jobStatus(live)).isEqualTo("PENDING");
        assertThat(impactSignatures.finish(live, CausalSignature.Role.IMPACT, jobFingerprint(live), "RETRY"))
                .isTrue();
        assertThat(jobStatus(live)).isEqualTo("RETRY");
        assertThat(jdbc.sql("""
                SELECT available_at > CURRENT_TIMESTAMP FROM impact_signature_jobs
                WHERE event_id = :id AND role = 'IMPACT'
                """).param("id", live).query(Boolean.class).single())
                .isTrue();
    }

    @Test
    void impactLookupExcludesSelfAndStaleVersionsThenRanksCausallyCloseSources() {
        var target = datedCandidate(UUID.randomUUID(), "2026-11-10T00:00:00Z");
        var close = datedCandidate(UUID.randomUUID(), "2026-11-09T00:00:00Z");
        var far = datedCandidate(UUID.randomUUID(), "2026-10-01T00:00:00Z");
        var stale = datedCandidate(UUID.randomUUID(), "2026-11-08T00:00:00Z");
        for (var facts : List.of(target, close, far, stale)) factsStore.apply(UUID.randomUUID(), facts);
        var exposure = signature(target, CausalSignature.Role.EXPOSURE, ImpactOntology.generatorVersion());
        impactSignatures.save(exposure);
        impactSignatures.save(signature(target, CausalSignature.Role.IMPACT, ImpactOntology.generatorVersion()));
        impactSignatures.save(signature(close, CausalSignature.Role.IMPACT, ImpactOntology.generatorVersion()));
        impactSignatures.save(signature(far, CausalSignature.Role.IMPACT, ImpactOntology.generatorVersion()));
        impactSignatures.save(signature(stale, CausalSignature.Role.IMPACT, "stale-generator"));

        assertThat(impactSignatures.overlapping(exposure, 10))
                .extracting(CausalSignature::eventId)
                .containsExactly(close.eventId(), far.eventId());
    }

    @Test
    void impactDirtyDebounceRoundsUpAndCapsTheBacklogDelay() {
        transactions.executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            var targetId = UUID.randomUUID();
            factsStore.apply(UUID.randomUUID(), candidate(targetId));
            jdbc.sql("DELETE FROM candidate_target_state WHERE target_event_id = :targetId")
                    .param("targetId", targetId)
                    .update();
            // Shadow the queue only for this transaction to isolate the backlog size from other tests.
            jdbc.sql("CREATE TEMP TABLE impact_signature_jobs (status TEXT NOT NULL) ON COMMIT DROP")
                    .update();
            jdbc.sql("INSERT INTO impact_signature_jobs VALUES ('SUCCESS')").update();

            assertThat(impactDirtyDelaySeconds(targetId)).isEqualTo(2);

            jdbc.sql("INSERT INTO impact_signature_jobs SELECT 'PENDING' FROM generate_series(1, 6)")
                    .update();
            assertThat(impactDirtyDelaySeconds(targetId)).isEqualTo(4);

            jdbc.sql("INSERT INTO impact_signature_jobs SELECT 'RETRY' FROM generate_series(1, 150)")
                    .update();
            assertThat(impactDirtyDelaySeconds(targetId)).isEqualTo(32);
        });
    }

    private int impactDirtyDelaySeconds(UUID targetId) {
        ReflectionTestUtils.invokeMethod(
                AopUtils.getTargetClass(factsStore), "markDirtyAfterImpactBatch", jdbc, targetId);
        return jdbc.sql("""
                SELECT EXTRACT(EPOCH FROM (dirty_not_before - CURRENT_TIMESTAMP))::INTEGER
                FROM candidate_target_state WHERE target_event_id = :targetId
                """).param("targetId", targetId).query(Integer.class).single();
    }

    private static CausalSignature signature(CandidateEventFacts facts, CausalSignature.Role role, String generator) {
        return new CausalSignature(
                facts.eventId(),
                role,
                generator,
                List.of("shared", "secondary"),
                "UNKNOWN",
                List.of(),
                "UNKNOWN",
                facts.fingerprint().value());
    }

    private String jobFingerprint(UUID eventId) {
        return jdbc.sql("SELECT facts_fingerprint FROM impact_signature_jobs WHERE event_id = :id AND role = 'IMPACT'")
                .param("id", eventId)
                .query(String.class)
                .single()
                .strip();
    }

    private String jobStatus(UUID eventId) {
        return jdbc.sql("SELECT status FROM impact_signature_jobs WHERE event_id = :id AND role = 'IMPACT'")
                .param("id", eventId)
                .query(String.class)
                .single();
    }

    @Test
    void rebindingAPendingPropositionReplacesTheResolvedSide() {
        var bindingId = UUID.randomUUID();
        var firstEvent = UUID.randomUUID();
        var secondEvent = UUID.randomUUID();
        var firstMention = UUID.randomUUID();
        var secondMention = UUID.randomUUID();
        assertThat(pendingPropositions.apply(
                        UUID.randomUUID(),
                        pending(bindingId, firstEvent, firstMention, "CAUSE", "PENDING_CAUSE_BINDING", 1)))
                .isEqualTo(CandidatePendingPropositionStore.Outcome.APPLIED);
        assertThat(pendingPropositions.apply(
                        UUID.randomUUID(),
                        pending(bindingId, secondEvent, secondMention, "EFFECT", "PENDING_EFFECT_BINDING", 2)))
                .isEqualTo(CandidatePendingPropositionStore.Outcome.APPLIED);

        assertThat(jdbc.sql("""
                        SELECT resolved_event_id, unresolved_mention_id, unresolved_side
                        FROM candidate_proposition_pending WHERE binding_id = :id
                        """)
                        .param("id", bindingId)
                        .query((row, number) -> List.of(
                                row.getObject("resolved_event_id", UUID.class),
                                row.getObject("unresolved_mention_id", UUID.class),
                                row.getString("unresolved_side")))
                        .single())
                .containsExactly(secondEvent, secondMention, "EFFECT");
    }

    @Test
    void promotedOpenBindingOwnsTheResolvedEventPairAcrossDuplicateAndStaleDelivery() {
        var bindingId = UUID.randomUUID();
        var source = UUID.randomUUID();
        var target = UUID.randomUUID();
        var promotedMention = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO candidate_mention_assignments(
                    mention_id,assignment_version,state,event_id,material_fingerprint)
                VALUES (:mention,2,'ASSIGNED',:target,:fingerprint)
                """)
                .param("mention", promotedMention)
                .param("target", target)
                .param("fingerprint", "cd".repeat(32))
                .update();
        var promoted = pending(bindingId, source, promotedMention, "EFFECT", "PROMOTED", 2);

        assertThat(pendingPropositions.apply(UUID.randomUUID(), promoted))
                .isEqualTo(CandidatePendingPropositionStore.Outcome.APPLIED);
        assertThat(pendingPropositions.apply(UUID.randomUUID(), promoted))
                .isEqualTo(CandidatePendingPropositionStore.Outcome.STALE);
        assertThat(pendingPropositions.openOwnedCausesOf(target)).containsExactly(source);

        assertThat(pendingPropositions.apply(
                        UUID.randomUUID(),
                        pending(bindingId, source, promotedMention, "EFFECT", "PENDING_EFFECT_BINDING", 1)))
                .isEqualTo(CandidatePendingPropositionStore.Outcome.STALE);
        assertThat(pendingPropositions.openOwnedCausesOf(target)).containsExactly(source);
    }

    @Test
    void repeatedDirtySignalsCoalesceButAChangeDuringAClaimSchedulesOneFollowUp() {
        var target = UUID.randomUUID();
        factsStore.apply(UUID.randomUUID(), candidate(target));
        var initial = revision(target);
        var binding = UUID.randomUUID();
        pendingPropositions.apply(
                UUID.randomUUID(), pending(binding, target, UUID.randomUUID(), "CAUSE", "PENDING_CAUSE_BINDING", 1));
        pendingPropositions.apply(
                UUID.randomUUID(), pending(binding, target, UUID.randomUUID(), "CAUSE", "PENDING_CAUSE_BINDING", 2));
        assertThat(revision(target))
                .as("unclaimed material work is level-triggered")
                .isEqualTo(initial);

        var claimed = dirtyTargets.claim(100).stream()
                .filter(item -> item.targetEventId().equals(target))
                .findFirst()
                .orElseThrow();
        pendingPropositions.apply(
                UUID.randomUUID(), pending(binding, target, UUID.randomUUID(), "CAUSE", "PENDING_CAUSE_BINDING", 3));
        pendingPropositions.apply(
                UUID.randomUUID(), pending(binding, target, UUID.randomUUID(), "CAUSE", "PENDING_CAUSE_BINDING", 4));
        assertThat(revision(target))
                .as("many changes during one claim schedule one replay")
                .isEqualTo(claimed.dirtyRevision() + 1);

        dirtyTargets.processed(target, claimed.dirtyRevision(), 1, configFingerprint());
        assertThat(dirty(target)).isTrue();
    }

    private static PendingBinding pending(
            UUID bindingId, UUID resolved, UUID mention, String side, String status, long version) {
        return new PendingBinding(
                bindingId, UUID.randomUUID(), status, resolved, mention, side, List.of(), "ab".repeat(32), version);
    }

    @Test
    void aStaleGroupRequestsOneRefreshAndSkipsADirtyTargetOrANewerManifestOfThatTarget() {
        var target = UUID.randomUUID();
        factsStore.apply(UUID.randomUUID(), candidate(target));
        var dirty = revision(target);
        var first = UUID.randomUUID();
        assertThat(targetRefresh.request(target, 0, first, UUID.randomUUID()))
                .isEqualTo(CandidateTargetRefresh.Outcome.SKIPPED_ALREADY_DIRTY);
        assertThat(revision(target)).isEqualTo(dirty);

        settle(target);
        var requested = UUID.randomUUID();
        assertThat(targetRefresh.request(target, 0, requested, UUID.randomUUID()))
                .isEqualTo(CandidateTargetRefresh.Outcome.REQUESTED);
        assertThat(revision(target)).isEqualTo(dirty + 1);
        assertThat(targetRefresh.request(target, 0, requested, UUID.randomUUID()))
                .isEqualTo(CandidateTargetRefresh.Outcome.DUPLICATE);
        assertThat(revision(target)).isEqualTo(dirty + 1);

        var other = UUID.randomUUID();
        factsStore.apply(UUID.randomUUID(), candidate(other));
        insertRun(other);
        settle(target);
        var settled = revision(target);
        assertThat(targetRefresh.request(target, 0, UUID.randomUUID(), UUID.randomUUID()))
                .as("a newer generation of another target does not skip this one")
                .isEqualTo(CandidateTargetRefresh.Outcome.REQUESTED);
        assertThat(revision(target)).isEqualTo(settled + 1);

        insertRun(target);
        settle(target);
        var quiet = revision(target);
        assertThat(targetRefresh.request(target, 0, UUID.randomUUID(), UUID.randomUUID()))
                .isEqualTo(CandidateTargetRefresh.Outcome.SKIPPED_NEWER_MANIFEST);
        assertThat(revision(target)).isEqualTo(quiet);
    }

    private CandidateEventFacts candidate(UUID id) {
        return new CandidateEventFacts(
                id,
                1,
                1,
                1,
                CandidateEventType.MARKET_MOVEMENT,
                Instant.parse("2026-02-01T00:00:00Z"),
                Instant.parse("2026-02-02T00:00:00Z"),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of());
    }

    private CandidateEventFacts datedCandidate(UUID id, String startValue) {
        var start = Instant.parse(startValue);
        return new CandidateEventFacts(
                id,
                1,
                1,
                1,
                CandidateEventType.MARKET_MOVEMENT,
                start,
                start.plusSeconds(1),
                CandidateEventFacts.TimeGranularity.INSTANT,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of());
    }

    private void settle(UUID targetId) {
        jdbc.sql("""
                UPDATE candidate_target_state SET processed_revision = dirty_revision WHERE target_event_id = :id
                """).param("id", targetId).update();
    }

    private void insertRun(UUID targetId) {
        var dirty = revision(targetId);
        jdbc.sql("""
                INSERT INTO candidate_search_runs (
                    run_id, target_event_id, dirty_revision, target_event_facts_version, target_membership_version,
                    target_snapshot_version, target_facts_fingerprint, config_generation, search_version,
                    config_fingerprint, pool_fingerprint, config_snapshot, pool_size_before, pool_size_after,
                    pool_truncated, selected_count, retained_not_selected_count, ineligible_counts,
                    correlation_id, causation_id
                ) VALUES (
                    :runId, :targetId, :dirty, 1, 1, 1, :hash, 1, 'it', :hash, :hash, '{}'::jsonb,
                    0, 0, FALSE, 0, 0, '{}'::jsonb, :correlationId, :causationId
                )
                """)
                .param("runId", UUID.randomUUID())
                .param("targetId", targetId)
                .param("dirty", dirty)
                .param("hash", "ab".repeat(32))
                .param("correlationId", UUID.randomUUID())
                .param("causationId", UUID.randomUUID())
                .update();
    }

    /** REL-43: the runbook queries of docs/causality-rc11-remediation.md stay valid (keep in sync). */
    @Test
    void provisionalAnchorRunbookQueriesRun() {
        var decisions = jdbc.sql("""
                WITH prov AS (
                    SELECT DISTINCT c.candidate_id
                    FROM causal_candidates c
                    JOIN LATERAL (
                        SELECT r.reason_codes FROM candidate_selection_results r
                        WHERE r.source_event_id = c.source_event_id AND r.target_event_id = c.target_event_id
                          AND r.selection_status = 'SELECTED'
                        ORDER BY r.created_at DESC LIMIT 1
                    ) latest ON TRUE
                    WHERE c.status = 'ACTIVE' AND jsonb_exists(latest.reason_codes, 'PROVISIONAL_ANCHOR')
                      AND c.activated_at > now() - interval '7 days'
                ), decided AS (
                    SELECT DISTINCT ON (d.candidate_id) d.candidate_id, d.outcome
                    FROM causal_decisions d JOIN prov USING (candidate_id)
                    ORDER BY d.candidate_id, d.decided_at DESC
                )
                SELECT (SELECT count(*) FROM prov) AS selected,
                       count(*) FILTER (WHERE outcome = 'ACCEPT') AS accepted,
                       count(*) FILTER (WHERE outcome = 'REJECT') AS rejected,
                       count(*) FILTER (WHERE outcome = 'DEFER') AS deferred
                FROM decided
                """).query((row, n) -> row.getLong("selected")).single();
        var frequent =
                jdbc.sql("""
                SELECT e.entity_type, e.canonical_name, count(*) AS events
                FROM events ev
                CROSS JOIN LATERAL jsonb_array_elements_text(
                    COALESCE(ev.canonical_constraints #> '{identities,provisionalEntityIds}', '[]'::jsonb)) pid
                JOIN entities e ON e.id = CAST(pid AS UUID) AND e.status = 'PROVISIONAL'
                GROUP BY e.entity_type, e.canonical_name
                HAVING count(*) >= 2
                ORDER BY events DESC
                LIMIT 30
                """).query((row, n) -> row.getString("canonical_name")).list();

        assertThat(decisions).isNotNegative();
        assertThat(frequent).isNotNull();
    }

    @Test
    void projectsRanksAndAtomicallyPublishesSelectedDiff() {
        var source = facts(
                new UUID(0, 8_101),
                CandidateEventType.NATURAL_DISASTER,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z");
        var target = facts(
                new UUID(0, 8_102),
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-03T00:00:00Z",
                "2026-02-04T00:00:00Z");
        factsStore.apply(UUID.randomUUID(), source);
        factsStore.apply(UUID.randomUUID(), target);
        drain(target.eventId());

        assertThat(count("candidate_search_runs", "target_event_id", target.eventId()))
                .isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT corpus_watermark FROM candidate_search_runs WHERE target_event_id = :targetId
                """)
                        .param("targetId", target.eventId())
                        .query(String.class)
                        .single())
                .matches("[0-9A-F]+/[0-9A-F]+");
        assertThat(jdbc.sql("""
                SELECT concat_ws('|', source_event_id, target_event_id, status, lifecycle_version)
                FROM causal_candidates WHERE target_event_id = :targetId
                """)
                        .param("targetId", target.eventId())
                        .query(String.class)
                        .single())
                .isEqualTo(source.eventId() + "|" + target.eventId() + "|ACTIVE|1");
        assertThat(selectedPayloadCount(target.eventId())).isEqualTo(1);
        assertThat(payloadHasFactVersions(target.eventId(), "causal-candidate.selected"))
                .isEqualTo(1);
        assertThat(targetSetManifestCount(target.eventId())).isEqualTo(1);
        assertThat(latestManifestSelectedCount(target.eventId())).isEqualTo(1);
        assertThat(latestManifestRank(target.eventId(), source.eventId())).isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM candidate_discovery_channels
                WHERE target_event_id = :targetId AND source_event_id = :sourceId
                """)
                        .param("targetId", target.eventId())
                        .param("sourceId", source.eventId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(latestManifest(target.eventId()).pairs().getFirst().channels())
                .singleElement()
                .satisfies(channel -> {
                    assertThat(channel.channel()).isEqualTo("ANCHOR");
                    assertThat(channel.quotaDecision()).isEqualTo("SELECTED");
                });

        var nextRevision = jdbc.sql("""
                UPDATE candidate_target_state SET dirty_revision = dirty_revision + 1
                WHERE target_event_id = :targetId RETURNING dirty_revision
                """)
                .param("targetId", target.eventId())
                .query(Long.class)
                .single();
        transactions.executeWithoutResult(status -> {
            assertThat(generator.execute(target.eventId(), nextRevision))
                    .isEqualTo(GenerateCandidateTarget.Outcome.NO_CHANGE);
            dirtyTargets.processed(target.eventId(), nextRevision, 1, configFingerprint());
        });
        assertThat(count("candidate_search_runs", "target_event_id", target.eventId()))
                .isEqualTo(1);
    }

    @Test
    void aRequestedRefreshRepublishesTheActiveCandidateWhenAnotherTargetHasANewerGeneration() {
        var source = facts(
                new UUID(0, 8_301),
                CandidateEventType.NATURAL_DISASTER,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z");
        var target = facts(
                new UUID(0, 8_302),
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-03T00:00:00Z",
                "2026-02-04T00:00:00Z");
        factsStore.apply(UUID.randomUUID(), source);
        factsStore.apply(UUID.randomUUID(), target);
        drain(target.eventId());
        var otherSource = facts(
                new UUID(0, 8_303),
                CandidateEventType.NATURAL_DISASTER,
                "2026-03-01T00:00:00Z",
                "2026-03-02T00:00:00Z");
        var otherTarget = facts(
                new UUID(0, 8_304),
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-03-03T00:00:00Z",
                "2026-03-04T00:00:00Z");
        factsStore.apply(UUID.randomUUID(), otherSource);
        factsStore.apply(UUID.randomUUID(), otherTarget);
        drain(otherTarget.eventId());
        var staleGeneration = jdbc.sql("""
                SELECT target_generation FROM candidate_search_runs WHERE target_event_id = :targetId
                """)
                .param("targetId", target.eventId())
                .query(Long.class)
                .single();
        jdbc.sql("""
                INSERT INTO candidate_target_refresh_requests
                    (group_id, target_event_id, stale_target_generation, outcome, correlation_id)
                VALUES (:groupId, :targetId, :generation, 'REQUESTED', :correlationId)
                """)
                .param("groupId", UUID.randomUUID())
                .param("targetId", target.eventId())
                .param("generation", staleGeneration)
                .param("correlationId", UUID.randomUUID())
                .update();
        var nextRevision = jdbc.sql("""
                UPDATE candidate_target_state SET dirty_revision = dirty_revision + 1, next_attempt_at = CURRENT_TIMESTAMP
                WHERE target_event_id = :targetId RETURNING dirty_revision
                """)
                .param("targetId", target.eventId())
                .query(Long.class)
                .single();
        transactions.executeWithoutResult(status -> {
            assertThat(generator.execute(target.eventId(), nextRevision))
                    .isEqualTo(GenerateCandidateTarget.Outcome.REPLACED);
            dirtyTargets.processed(target.eventId(), nextRevision, 1, configFingerprint());
        });

        assertThat(count("candidate_search_runs", "target_event_id", target.eventId()))
                .isEqualTo(2);
        assertThat(targetSetManifestCount(target.eventId())).isEqualTo(2);
        var manifests = jdbc.sql("""
                SELECT payload::text FROM outbox_events
                WHERE event_type = 'causal-candidate.target-selection-completed'
                  AND payload->>'targetEventId' = :targetId
                ORDER BY (payload->>'targetGeneration')::bigint
                """)
                .param("targetId", target.eventId().toString())
                .query(String.class)
                .list();
        var json = context.getBean(ObjectMapper.class);
        var firstSources = manifestSources(json, manifests.getFirst());
        var secondSources = manifestSources(json, manifests.getLast());
        assertThat(firstSources).contains(source.eventId());
        assertThat(secondSources).containsExactlyElementsOf(firstSources);
        var register = context.getBean(RegisterCandidateInput.class);
        for (var payload : manifests) {
            var manifest = json.readValue(payload, CandidateTargetSet.class);
            register.manifest(TargetSetMapper.map(manifest), GroupOrigin.ONLINE, manifest.messageId());
        }
        var again = register.manifest(
                TargetSetMapper.map(json.readValue(manifests.getLast(), CandidateTargetSet.class)),
                GroupOrigin.ONLINE,
                json.readValue(manifests.getLast(), CandidateTargetSet.class).messageId());
        assertThat(again).isEqualTo(CausalAnalysisStore.ManifestOutcome.DUPLICATE);
        assertThat(jdbc.sql("""
                SELECT g.status FROM causal_target_groups g
                JOIN causal_group_pairs p ON p.group_id = g.group_id
                WHERE g.target_event_id = :targetId AND p.source_event_id = :sourceId
                ORDER BY g.target_generation DESC LIMIT 1
                """)
                        .param("targetId", target.eventId())
                        .param("sourceId", source.eventId())
                        .query(String.class)
                        .single())
                .isEqualTo("READY");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_target_groups WHERE target_event_id = :targetId
                """)
                        .param("targetId", target.eventId())
                        .query(Long.class)
                        .single())
                .isEqualTo(2);

        var restart = jdbc.sql("""
                UPDATE candidate_target_state SET dirty_revision = dirty_revision + 1
                WHERE target_event_id = :targetId RETURNING dirty_revision
                """)
                .param("targetId", target.eventId())
                .query(Long.class)
                .single();
        transactions.executeWithoutResult(status -> {
            assertThat(generator.execute(target.eventId(), restart))
                    .isEqualTo(GenerateCandidateTarget.Outcome.NO_CHANGE);
            dirtyTargets.processed(target.eventId(), restart, 1, configFingerprint());
        });
        assertThat(count("candidate_search_runs", "target_event_id", target.eventId()))
                .isEqualTo(2);
    }

    @Test
    void staleAndSameVersionMessagesCannotRollProjectionBackOrForkIt() {
        var event = facts(
                new UUID(0, 8_201), CandidateEventType.MARKET_MOVEMENT, "2026-03-01T00:00:00Z", "2026-03-02T00:00:00Z");
        assertThat(factsStore.apply(UUID.randomUUID(), event))
                .isEqualTo(CandidateEventFactsStore.ProjectionOutcome.APPLIED);
        var auditOnly = new CandidateEventFacts(
                event.eventId(),
                event.eventFactsVersion(),
                2,
                2,
                event.eventType(),
                event.timeStart(),
                event.timeEndExclusive(),
                event.timeGranularity(),
                event.lifecycleStatus(),
                event.consistencyStatus(),
                event.identityStatus(),
                event.entities());
        assertThat(factsStore.apply(UUID.randomUUID(), auditOnly))
                .isEqualTo(CandidateEventFactsStore.ProjectionOutcome.AUDIT_ONLY);
        assertThat(factsStore.apply(UUID.randomUUID(), event))
                .isEqualTo(CandidateEventFactsStore.ProjectionOutcome.AUDIT_ONLY);
        assertThat(count("candidate_event_facts", "event_id", event.eventId())).isEqualTo(1);

        var newer = event(
                new UUID(0, 8_202),
                2,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-03-01T00:00:00Z",
                "2026-03-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(new UUID(0, 8_301), CandidateEntityRole.ASSET)));
        var older = event(
                newer.eventId(),
                1,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-03-01T00:00:00Z",
                "2026-03-09T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                newer.entities());
        assertThat(factsStore.apply(UUID.randomUUID(), newer))
                .isEqualTo(CandidateEventFactsStore.ProjectionOutcome.APPLIED);
        assertThat(factsStore.apply(UUID.randomUUID(), older))
                .isEqualTo(CandidateEventFactsStore.ProjectionOutcome.STALE);
        assertThat(storedFactsVersion(newer.eventId())).isEqualTo(2);
        assertThat(storedEnd(newer.eventId())).isEqualTo(Instant.parse("2026-03-02T00:00:00Z"));

        var current = event(
                new UUID(0, 8_203),
                1,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-04-01T00:00:00Z",
                "2026-04-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(new UUID(0, 8_302), CandidateEntityRole.ASSET)));
        factsStore.apply(UUID.randomUUID(), current);
        var forked = new CandidateEventFacts(
                current.eventId(),
                current.eventFactsVersion(),
                current.membershipVersion(),
                current.snapshotVersion(),
                current.eventType(),
                current.timeStart(),
                current.timeEndExclusive(),
                current.timeGranularity(),
                current.lifecycleStatus(),
                current.consistencyStatus(),
                current.identityStatus(),
                current.entities(),
                Fingerprint.sha256("forked-candidate-facts"));
        assertThatThrownBy(() -> factsStore.apply(UUID.randomUUID(), forked))
                .isInstanceOf(CandidateFactsContractException.class);
        assertThat(storedFingerprint(current.eventId()))
                .isEqualTo(current.fingerprint().value());
    }

    @Test
    void lateSourceAndSourceFactChangeMarkTheExistingTarget() {
        var shared = new UUID(0, 8_401);
        var target = event(
                new UUID(0, 8_411),
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-03T00:00:00Z",
                "2026-02-04T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.FACILITY)));
        factsStore.apply(UUID.randomUUID(), target);
        var before = revision(target.eventId());
        var source = event(
                new UUID(0, 8_412),
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.LOCATION)));
        factsStore.apply(UUID.randomUUID(), source);
        assertThat(revision(target.eventId())).isEqualTo(before);
        assertThat(dirty(target.eventId())).isTrue();

        drain(target.eventId());
        var drained = revision(target.eventId());
        var dropped = event(
                source.eventId(),
                2,
                CandidateEventType.NATURAL_DISASTER,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of());
        factsStore.apply(UUID.randomUUID(), dropped);
        assertThat(revision(target.eventId())).isGreaterThan(drained);
        assertThat(dirty(target.eventId())).isTrue();
    }

    @Test
    void processedRevisionDoesNotEraseANewerDirtyRevision() {
        var shared = new UUID(0, 8_501);
        var pair = eligiblePair(new UUID(0, 8_511), new UUID(0, 8_512), shared);
        factsStore.apply(UUID.randomUUID(), pair.source());
        factsStore.apply(UUID.randomUUID(), pair.target());
        drain(pair.target().eventId());
        var captured = revision(pair.target().eventId());

        transactions.executeWithoutResult(status -> {
            jdbc.sql("""
                    UPDATE candidate_target_state SET dirty_revision = dirty_revision + 1
                    WHERE target_event_id = :targetId
                    """).param("targetId", pair.target().eventId()).update();
            assertThat(generator.execute(pair.target().eventId(), captured))
                    .isEqualTo(GenerateCandidateTarget.Outcome.NO_CHANGE);
            dirtyTargets.processed(pair.target().eventId(), captured, 1, configFingerprint());
        });

        assertThat(revision(pair.target().eventId()))
                .isGreaterThan(processedRevision(pair.target().eventId()));
    }

    @Test
    void poolReturningToAnEarlierShapeCreatesThreeRuns() {
        var shared = new UUID(0, 8_601);
        var target = event(
                new UUID(0, 8_611),
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-10T00:00:00Z",
                "2026-02-11T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.FACILITY)));
        var first = event(
                new UUID(0, 8_612),
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.LOCATION)));
        var second = event(
                new UUID(0, 8_613),
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-02-03T00:00:00Z",
                "2026-02-04T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.LOCATION)));
        factsStore.apply(UUID.randomUUID(), target);
        factsStore.apply(UUID.randomUUID(), first);
        drain(target.eventId());

        factsStore.apply(UUID.randomUUID(), withoutEntities(first, 2));
        factsStore.apply(UUID.randomUUID(), second);
        drain(target.eventId());

        factsStore.apply(
                UUID.randomUUID(),
                event(
                        first.eventId(),
                        3,
                        first.eventType(),
                        "2026-02-01T00:00:00Z",
                        "2026-02-02T00:00:00Z",
                        CandidateEventFacts.LifecycleStatus.OCCURRED,
                        first.entities()));
        factsStore.apply(UUID.randomUUID(), withoutEntities(second, 2));
        drain(target.eventId());

        assertThat(count("candidate_search_runs", "target_event_id", target.eventId()))
                .isEqualTo(3);
        assertThat(activeSource(target.eventId())).isEqualTo(first.eventId());
    }

    @Test
    void newSourceDisplacesPreviousCandidateAndPublishesFactVersions() {
        var shared = new UUID(0, 8_701);
        var target = event(
                new UUID(0, 8_710),
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.FACILITY)));
        var displaced = event(
                new UUID(0, 8_711),
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.LOCATION)));
        factsStore.apply(UUID.randomUUID(), target);
        factsStore.apply(UUID.randomUUID(), displaced);
        drain(target.eventId());

        for (int day = 1; day <= 20; day++) {
            var end = Instant.parse("2026-01-02T00:00:00Z").plus(Duration.ofDays(day));
            factsStore.apply(
                    UUID.randomUUID(),
                    event(
                            new UUID(0, 8_720 + day),
                            1,
                            CandidateEventType.NATURAL_DISASTER,
                            end.minus(Duration.ofDays(1)).toString(),
                            end.toString(),
                            CandidateEventFacts.LifecycleStatus.OCCURRED,
                            List.of(anchor(shared, CandidateEntityRole.LOCATION))));
        }
        drain(target.eventId());

        assertThat(candidateStatus(displaced.eventId(), target.eventId())).isEqualTo("STALE");
        assertThat(invalidationReason(displaced.eventId(), target.eventId())).isEqualTo("RANK_DISPLACED");
        assertThat(payloadHasFactVersions(target.eventId(), "causal-candidate.invalidated"))
                .isPositive();
        assertThat(activeCandidateCount(target.eventId())).isEqualTo(20);
    }

    @Test
    void concurrentOlderBootstrapFactsCannotOverwriteANewerUncommittedProjection() throws Exception {
        var entities = List.of(anchor(new UUID(0, 9_901), CandidateEntityRole.ASSET));
        var id = new UUID(0, 9_902);
        factsStore.apply(
                UUID.randomUUID(),
                event(
                        id,
                        1,
                        CandidateEventType.MARKET_MOVEMENT,
                        "2026-05-01T00:00:00Z",
                        "2026-05-02T00:00:00Z",
                        CandidateEventFacts.LifecycleStatus.OCCURRED,
                        entities));
        var newer = event(
                id,
                3,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-05-01T00:00:00Z",
                "2026-05-03T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entities);
        var older = event(
                id,
                2,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-05-01T00:00:00Z",
                "2026-05-09T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                entities);
        var newerApplied = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var online = executor.submit(() -> transactions.executeWithoutResult(status -> {
                factsStore.apply(UUID.randomUUID(), newer);
                newerApplied.countDown();
                sleep(Duration.ofMillis(500));
            }));
            assertThat(newerApplied.await(5, TimeUnit.SECONDS)).isTrue();
            var bootstrap = executor.submit(() -> factsStore.apply(UUID.randomUUID(), older));

            online.get(10, TimeUnit.SECONDS);
            assertThat(bootstrap.get(10, TimeUnit.SECONDS)).isEqualTo(CandidateEventFactsStore.ProjectionOutcome.STALE);
        }

        assertThat(storedFactsVersion(id)).isEqualTo(3);
        assertThat(storedEnd(id)).isEqualTo(Instant.parse("2026-05-03T00:00:00Z"));
    }

    @Test
    void invalidationNamesTheRunThatSelectedTheUnchangedEvaluation() {
        var shared = new UUID(0, 9_951);
        var pair = eligiblePair(new UUID(0, 9_961), new UUID(0, 9_962), shared);
        factsStore.apply(UUID.randomUUID(), pair.source());
        factsStore.apply(UUID.randomUUID(), pair.target());
        drain(pair.target().eventId());
        var selectingRun = activeRun(pair.target().eventId());

        factsStore.apply(UUID.randomUUID(), sourceAt(new UUID(0, 9_963), shared, "2026-02-03T00:00:00Z"));
        drain(pair.target().eventId());
        assertThat(activeRun(pair.target().eventId())).isNotEqualTo(selectingRun);
        assertThat(selectedPayloadCountForSource(
                        pair.target().eventId(), pair.source().eventId()))
                .isEqualTo(1);

        factsStore.apply(UUID.randomUUID(), withoutEntities(pair.source(), 2));
        drain(pair.target().eventId());

        assertThat(jdbc.sql("""
                SELECT concat_ws('|', invalidated.payload->>'runId', selected.payload->>'runId',
                                 invalidated.payload->>'invalidatedByRunId')
                FROM outbox_events invalidated
                JOIN outbox_events selected
                  ON selected.event_type = 'causal-candidate.selected'
                 AND selected.payload->>'candidateId' = invalidated.payload->>'candidateId'
                WHERE invalidated.event_type = 'causal-candidate.invalidated'
                  AND invalidated.payload->>'sourceEventId' = :sourceId
                  AND invalidated.payload->>'targetEventId' = :targetId
                """)
                        .param("sourceId", pair.source().eventId().toString())
                        .param("targetId", pair.target().eventId().toString())
                        .query(String.class)
                        .single())
                .isEqualTo(selectingRun + "|" + selectingRun + "|"
                        + activeRun(pair.target().eventId()));
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    @Test
    void invalidationDescribesThePreviousEvaluationAndSelectedDescribesTheNewOne() {
        var shared = new UUID(0, 9_701);
        var pair = eligiblePair(new UUID(0, 9_711), new UUID(0, 9_712), shared);
        factsStore.apply(UUID.randomUUID(), pair.source());
        factsStore.apply(UUID.randomUUID(), pair.target());
        drain(pair.target().eventId());

        var changed = event(
                pair.source().eventId(),
                2,
                pair.source().eventType(),
                "2026-01-31T00:00:00Z",
                "2026-02-01T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                pair.source().entities());
        factsStore.apply(UUID.randomUUID(), changed);
        drain(pair.target().eventId());

        assertThat(jdbc.sql("""
                SELECT payload->>'sourceEventFactsVersion'
                FROM outbox_events
                WHERE event_type = 'causal-candidate.invalidated'
                  AND payload->>'sourceEventId' = :sourceId
                  AND payload->>'targetEventId' = :targetId
                ORDER BY created_at DESC LIMIT 1
                """)
                        .param("sourceId", pair.source().eventId().toString())
                        .param("targetId", pair.target().eventId().toString())
                        .query(String.class)
                        .single())
                .isEqualTo("1");
        assertThat(jdbc.sql("""
                SELECT payload->>'sourceEventFactsVersion'
                FROM outbox_events
                WHERE event_type = 'causal-candidate.selected'
                  AND payload->>'sourceEventId' = :sourceId
                  AND payload->>'targetEventId' = :targetId
                ORDER BY created_at DESC, event_id DESC LIMIT 1
                """)
                        .param("sourceId", pair.source().eventId().toString())
                        .param("targetId", pair.target().eventId().toString())
                        .query(String.class)
                        .single())
                .isEqualTo("2");
        var invalidatedVersion = jdbc.sql("""
                SELECT (payload->>'lifecycleVersion')::bigint
                FROM outbox_events
                WHERE event_type = 'causal-candidate.invalidated'
                  AND payload->>'sourceEventId' = :sourceId
                  AND payload->>'targetEventId' = :targetId
                ORDER BY created_at DESC, event_id DESC LIMIT 1
                """)
                .param("sourceId", pair.source().eventId().toString())
                .param("targetId", pair.target().eventId().toString())
                .query(Long.class)
                .single();
        var selectedVersion = jdbc.sql("""
                SELECT (payload->>'lifecycleVersion')::bigint
                FROM outbox_events
                WHERE event_type = 'causal-candidate.selected'
                  AND payload->>'sourceEventId' = :sourceId
                  AND payload->>'targetEventId' = :targetId
                  AND payload->>'sourceEventFactsVersion' = '2'
                ORDER BY created_at DESC, event_id DESC LIMIT 1
                """)
                .param("sourceId", pair.source().eventId().toString())
                .param("targetId", pair.target().eventId().toString())
                .query(Long.class)
                .single();
        assertThat(invalidatedVersion).isEqualTo(2);
        assertThat(selectedVersion).isEqualTo(3);
    }

    @Test
    void targetSetManifestCarriesCurrentRunDataForUnchangedCandidate() {
        var shared = new UUID(0, 9_801);
        var pair = eligiblePair(new UUID(0, 9_811), new UUID(0, 9_812), shared);
        factsStore.apply(UUID.randomUUID(), pair.source());
        factsStore.apply(UUID.randomUUID(), pair.target());
        drain(pair.target().eventId());

        assertThat(selectedPayloadCount(pair.target().eventId())).isEqualTo(1);
        assertThat(latestManifestRank(pair.target().eventId(), pair.source().eventId()))
                .isEqualTo(1);

        var closer = sourceAt(new UUID(0, 9_813), shared, "2026-02-03T00:00:00Z");
        factsStore.apply(UUID.randomUUID(), closer);
        drain(pair.target().eventId());

        assertThat(selectedPayloadCountForSource(
                        pair.target().eventId(), pair.source().eventId()))
                .isEqualTo(1);
        assertThat(targetSetManifestCount(pair.target().eventId())).isEqualTo(2);
        assertThat(latestManifestSelectedCount(pair.target().eventId())).isEqualTo(2);
        assertThat(latestManifestRun(pair.target().eventId()))
                .isEqualTo(activeRun(pair.target().eventId()));
        assertThat(latestManifestRank(pair.target().eventId(), pair.source().eventId()))
                .isEqualTo(2);
        assertThat(latestManifestLifecycleVersion(
                        pair.target().eventId(), pair.source().eventId()))
                .isEqualTo(1);
        assertThat(latestManifestSourceFactsVersion(
                        pair.target().eventId(), pair.source().eventId()))
                .isEqualTo(1);
    }

    @Test
    void manifestsAreOrderedByTargetGenerationAndMatchTheActiveExport() {
        var shared = new UUID(0, 9_851);
        var pair = eligiblePair(new UUID(0, 9_861), new UUID(0, 9_862), shared);
        var target = pair.target().eventId();
        factsStore.apply(UUID.randomUUID(), pair.source());
        factsStore.apply(UUID.randomUUID(), pair.target());
        drain(target);
        var first = latestManifest(target);

        factsStore.apply(UUID.randomUUID(), sourceAt(new UUID(0, 9_863), shared, "2026-02-03T00:00:00Z"));
        drain(target);
        var second = latestManifest(target);

        assertThat(second.targetGeneration()).isGreaterThan(first.targetGeneration());
        assertThat(second.runId()).isEqualTo(activeRun(target));
        assertThat(second.selectedSetFingerprint()).isNotEqualTo(first.selectedSetFingerprint());
        var reader = context.getBean(ActiveCandidateTargetSetReader.class);
        var cursor = new UUID(0, 9_861).toString();
        var exported = reader.readAfter(cursor, 1).items();
        assertThat(exported)
                .singleElement()
                .usingRecursiveComparison()
                .ignoringFields("messageId")
                .isEqualTo(second);
        assertThat(exported.getFirst().messageId()).isNull();

        transactions.executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            // Older selection rows may have no materialized channels. Other pairs can still have them.
            var removed = jdbc.sql("""
                    DELETE FROM candidate_discovery_channels WHERE run_id = :runId AND source_event_id = :sourceId
                    """)
                    .param("runId", second.runId())
                    .param("sourceId", pair.source().eventId())
                    .update();
            assertThat(removed).isOne();
            assertThat(reader.readAfter(cursor, 1).items())
                    .singleElement()
                    .usingRecursiveComparison()
                    .ignoringFields("messageId")
                    .isEqualTo(second);
        });

        // An ineligible target still closes its previous set with an empty manifest.
        factsStore.apply(
                UUID.randomUUID(),
                event(
                        target,
                        2,
                        pair.target().eventType(),
                        pair.target().timeStart().toString(),
                        pair.target().timeEndExclusive().toString(),
                        CandidateEventFacts.LifecycleStatus.PLANNED,
                        pair.target().entities()));
        drain(target);
        var empty = latestManifest(target);
        assertThat(empty.targetGeneration()).isGreaterThan(second.targetGeneration());
        assertThat(empty.pairs()).isEmpty();
        assertThat(empty.selectedCount()).isZero();
    }

    @Test
    void articleClaimsMakeCandidatesWithoutASharedEntityImpliedFlaggedAndRemovalStalesThem() {
        var claims = context.getBean(CandidateClaimLinkStore.class);
        var target = claimTarget(new UUID(0, 12_001));
        // Another entity, an incompatible type, outside the 30-day window and only provisionally identified.
        var claimed = new CandidateEventFacts(
                new UUID(0, 12_002),
                1,
                1,
                1,
                CandidateEventType.FUNDING,
                Instant.parse("2026-03-01T00:00:00Z"),
                Instant.parse("2026-03-02T00:00:00Z"),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                List.of(anchor(new UUID(0, 12_003), CandidateEntityRole.INVESTOR)));
        var implied = event(
                new UUID(0, 12_004),
                1,
                CandidateEventType.FUNDING,
                "2026-05-01T00:00:00Z",
                "2026-05-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(new UUID(0, 12_005), CandidateEntityRole.INVESTOR)));
        factsStore.apply(UUID.randomUUID(), target);
        factsStore.apply(UUID.randomUUID(), claimed);
        factsStore.apply(UUID.randomUUID(), implied);
        drain(target.eventId());
        assertThat(activePairs(List.of(target.eventId()))).isEmpty();

        var linkId = UUID.randomUUID();
        var message = UUID.randomUUID();
        var explicit = new CandidateClaimLinkStore.ClaimLink(
                linkId, claimed.eventId(), target.eventId(), 1, true, "EXPLICIT", 2, "c1".repeat(32));
        assertThat(claims.apply(message, explicit)).isEqualTo(CandidateClaimLinkStore.Outcome.APPLIED);
        assertThat(claims.apply(message, explicit)).isEqualTo(CandidateClaimLinkStore.Outcome.DUPLICATE);
        claims.apply(
                UUID.randomUUID(),
                new CandidateClaimLinkStore.ClaimLink(
                        UUID.randomUUID(),
                        implied.eventId(),
                        target.eventId(),
                        1,
                        true,
                        "IMPLIED",
                        1,
                        "c2".repeat(32)));
        drain(target.eventId());

        // REL-26: IMPLIED claims are candidates too (default on), after EXPLICIT and flagged IMPLIED_CLAIM.
        assertThat(activePairs(List.of(target.eventId())))
                .containsExactlyInAnyOrder(
                        claimed.eventId() + "|" + target.eventId(), implied.eventId() + "|" + target.eventId());
        var pairs = latestManifest(target.eventId()).pairs();
        var pair = pairs.stream()
                .filter(it -> it.sourceEventId().equals(claimed.eventId()))
                .findFirst()
                .orElseThrow();
        assertThat(pair.origin()).isEqualTo(CandidateTargetSetPair.ARTICLE_CLAIM);
        assertThat(pair.signals().sharedEntityCount()).isZero();
        assertThat(pair.signals().reasonCodes())
                .containsExactly("ARTICLE_CLAIM", "PROVISIONAL_IDENTITY", "OUTSIDE_TIME_WINDOW");
        var impliedPair = pairs.stream()
                .filter(it -> it.sourceEventId().equals(implied.eventId()))
                .findFirst()
                .orElseThrow();
        assertThat(impliedPair.origin()).isEqualTo(CandidateTargetSetPair.ARTICLE_CLAIM);
        assertThat(impliedPair.signals().reasonCodes()).startsWith("ARTICLE_CLAIM", "IMPLIED_CLAIM");

        assertThat(claims.apply(
                        UUID.randomUUID(),
                        new CandidateClaimLinkStore.ClaimLink(
                                linkId, claimed.eventId(), target.eventId(), 2, false, null, 0, "c3".repeat(32))))
                .isEqualTo(CandidateClaimLinkStore.Outcome.APPLIED);
        assertThat(claims.apply(UUID.randomUUID(), explicit))
                .as("an older version never revives the link")
                .isEqualTo(CandidateClaimLinkStore.Outcome.STALE);
        drain(target.eventId());

        assertThat(activePairs(List.of(target.eventId()))).containsExactly(implied.eventId() + "|" + target.eventId());
        assertThat(latestManifest(target.eventId()).pairs())
                .extracting(CandidateTargetSetPair::sourceEventId)
                .containsExactly(implied.eventId());
    }

    @Test
    void claimSourceWhoseFactsArriveLaterStillBecomesACandidate() {
        var claims = context.getBean(CandidateClaimLinkStore.class);
        var target = claimTarget(new UUID(0, 12_011));
        var late = event(
                new UUID(0, 12_012),
                1,
                CandidateEventType.FUNDING,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(new UUID(0, 12_013), CandidateEntityRole.INVESTOR)));
        factsStore.apply(UUID.randomUUID(), target);
        drain(target.eventId());
        claims.apply(
                UUID.randomUUID(),
                new CandidateClaimLinkStore.ClaimLink(
                        UUID.randomUUID(), late.eventId(), target.eventId(), 1, true, "EXPLICIT", 1, "d1".repeat(32)));
        drain(target.eventId());
        assertThat(activePairs(List.of(target.eventId()))).isEmpty();

        factsStore.apply(UUID.randomUUID(), late);
        drain(target.eventId());

        assertThat(activePairs(List.of(target.eventId()))).containsExactly(late.eventId() + "|" + target.eventId());
        assertThat(latestManifest(target.eventId()).pairs().getFirst().signals().reasonCodes())
                .containsExactly("ARTICLE_CLAIM", "OUTSIDE_TIME_WINDOW");
    }

    /** A target with its own entity, so no other test's Event shares it. */
    @Test
    void lateIssuerNewsMarksTheEarlierStockMoveDirtyThroughItsAnchorGroup() {
        var group = "d".repeat(64);
        var stockMove = event(
                new UUID(0, 33_002),
                1,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-09-02T00:00:00Z",
                "2026-09-03T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(new CandidateEventFacts.EntityFact(new UUID(33, 2), POLICY_KEY, 1, "ASSET", false, group)));
        factsStore.apply(UUID.randomUUID(), stockMove);
        drain(stockMove.eventId());
        assertThat(activePairs(List.of(stockMove.eventId()))).isEmpty();

        var results = event(
                new UUID(0, 33_001),
                1,
                CandidateEventType.FINANCIAL_RESULTS,
                "2026-09-01T00:00:00Z",
                "2026-09-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(new CandidateEventFacts.EntityFact(new UUID(33, 1), POLICY_KEY, 1, "COMPANY", false, group)));
        factsStore.apply(UUID.randomUUID(), results);

        assertThat(dirty(stockMove.eventId()))
                .as("the issuer news re-searches the stock move (REL-31 gap)")
                .isTrue();
        drain(stockMove.eventId());
        assertThat(activePairs(List.of(stockMove.eventId())))
                .containsExactly(results.eventId() + "|" + stockMove.eventId());
    }

    @Test
    void provisionalAnchorReaderFindsSourcesSharingTheSameProvisionalEntity() {
        var startup = new UUID(34, 1);
        var target = event(
                new UUID(0, 34_002),
                1,
                CandidateEventType.FINANCIAL_RESULTS,
                "2026-09-12T00:00:00Z",
                "2026-09-13T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(new CandidateEventFacts.EntityFact(startup, POLICY_KEY, 1, "COMPANY", true)));
        var source = event(
                new UUID(0, 34_001),
                1,
                CandidateEventType.LEADERSHIP_CHANGE,
                "2026-09-10T00:00:00Z",
                "2026-09-11T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(new CandidateEventFacts.EntityFact(startup, POLICY_KEY, 1, "ORGANIZATION", true)));
        factsStore.apply(UUID.randomUUID(), source);
        factsStore.apply(UUID.randomUUID(), target);

        assertThat(poolReader.findSourcesByProvisionalAnchor(target, startup, 10))
                .extracting(CandidateEventFacts::eventId)
                .containsExactly(source.eventId());
        assertThat(poolReader.findSources(target, startup, 10))
                .as("confirmed search ignores it")
                .isEmpty();
    }

    @Test
    void highFanOutCountsDistinctEventsOfConfirmedEntitiesOnly() {
        var hub = new UUID(32, 1);
        var rare = new UUID(32, 2);
        for (var index = 0; index < 3; index++) {
            factsStore.apply(
                    UUID.randomUUID(),
                    event(
                            new UUID(0, 32_100 + index),
                            1,
                            CandidateEventType.MARKET_MOVEMENT,
                            "2026-08-0" + (index + 1) + "T00:00:00Z",
                            "2026-08-0" + (index + 2) + "T00:00:00Z",
                            CandidateEventFacts.LifecycleStatus.OCCURRED,
                            List.of(anchor(hub, CandidateEntityRole.ASSET))));
        }
        factsStore.apply(
                UUID.randomUUID(),
                event(
                        new UUID(0, 32_200),
                        1,
                        CandidateEventType.MARKET_MOVEMENT,
                        "2026-08-05T00:00:00Z",
                        "2026-08-06T00:00:00Z",
                        CandidateEventFacts.LifecycleStatus.OCCURRED,
                        List.of(anchor(rare, CandidateEntityRole.ASSET))));

        assertThat(poolReader.highFanOutEntities(List.of(hub, rare), 3)).containsExactly(hub);
        assertThat(poolReader.highFanOutEntities(List.of(hub, rare), 4)).isEmpty();
        assertThat(poolReader.highFanOutEntities(List.of(), 1)).isEmpty();
    }

    @Test
    void issuerNewsAndItsStockMoveBecomeACandidateThroughTheAnchorGroup() {
        var group = "c".repeat(64);
        var company = new UUID(31, 1);
        var stock = new UUID(31, 2);
        var results = event(
                new UUID(0, 31_001),
                1,
                CandidateEventType.FINANCIAL_RESULTS,
                "2026-07-01T00:00:00Z",
                "2026-07-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(new CandidateEventFacts.EntityFact(company, POLICY_KEY, 1, "COMPANY", false, group)));
        var stockMove = event(
                new UUID(0, 31_002),
                1,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-07-02T00:00:00Z",
                "2026-07-03T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(new CandidateEventFacts.EntityFact(stock, POLICY_KEY, 1, "ASSET", false, group)));
        factsStore.apply(UUID.randomUUID(), results);
        factsStore.apply(UUID.randomUUID(), stockMove);

        assertThat(factsStore
                        .find(stockMove.eventId())
                        .orElseThrow()
                        .entities()
                        .getFirst()
                        .anchorGroupKey())
                .isEqualTo(group);
        assertThat(poolReader.findSources(stockMove, stock, 10))
                .as("by entity only")
                .isEmpty();
        assertThat(poolReader.findSources(stockMove, stock, group, 10))
                .extracting(CandidateEventFacts::eventId)
                .containsExactly(results.eventId());

        drain(stockMove.eventId());

        assertThat(activePairs(List.of(stockMove.eventId())))
                .containsExactly(results.eventId() + "|" + stockMove.eventId());
        assertThat(latestManifest(stockMove.eventId())
                        .pairs()
                        .getFirst()
                        .signals()
                        .reasonCodes())
                .containsExactly("ELIGIBLE", "ANCHOR_GROUP");
    }

    private CandidateEventFacts claimTarget(UUID id) {
        return event(
                id,
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-06-03T00:00:00Z",
                "2026-06-04T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(new UUID(1, id.getLeastSignificantBits()), CandidateEntityRole.FACILITY)));
    }

    private CandidateTargetSet latestManifest(UUID targetId) {
        var payload = jdbc.sql("""
                SELECT payload::text FROM outbox_events
                WHERE event_type = 'causal-candidate.target-selection-completed'
                  AND payload->>'targetEventId' = :targetId
                ORDER BY (payload->>'targetGeneration')::bigint DESC LIMIT 1
                """)
                .param("targetId", targetId.toString())
                .query(String.class)
                .single();
        return context.getBean(ObjectMapper.class).readValue(payload, CandidateTargetSet.class);
    }

    @Test
    void hubEntityRespectsPerEntityLimitAndRetrievalStaysOnTheProjection() {
        var shared = new UUID(0, 8_801);
        var target = event(
                new UUID(0, 8_810),
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.FACILITY)));
        factsStore.apply(UUID.randomUUID(), target);
        var closest = sourceAt(new UUID(0, 8_821), shared, "2026-01-31T00:00:00Z");
        var next = sourceAt(new UUID(0, 8_822), shared, "2026-01-20T00:00:00Z");
        factsStore.apply(UUID.randomUUID(), sourceAt(new UUID(0, 8_823), shared, "2026-01-10T00:00:00Z"));
        factsStore.apply(UUID.randomUUID(), sourceAt(new UUID(0, 8_824), shared, "2026-01-03T00:00:00Z"));
        factsStore.apply(UUID.randomUUID(), closest);
        factsStore.apply(UUID.randomUUID(), next);

        assertThat(poolReader.findSources(target, shared, 2))
                .extracting(CandidateEventFacts::eventId)
                .containsExactly(closest.eventId(), next.eventId());

        var plan = String.join(
                "\n",
                jdbc.sql("""
                EXPLAIN SELECT source.event_id
                FROM candidate_event_facts source
                JOIN candidate_event_entities anchor ON anchor.event_id = source.event_id
                WHERE anchor.entity_id = :anchorId AND NOT anchor.provisional
                  AND source.event_id <> :targetId
                """)
                        .param("anchorId", shared)
                        .param("targetId", target.eventId())
                        .query(String.class)
                        .list());
        assertThat(plan).contains("candidate_event_facts");
        assertThat(plan).doesNotContain("event_constraint_snapshots");
        assertThat(plan).doesNotContainPattern("\\bevents\\b");
    }

    /** REL-45: the SQL prefilter is visible per reason, and the run stores the whole funnel. */
    @Test
    void funnelCountsSqlPrefilterReasonsAndTheRunStoresIt() {
        var shared = new UUID(0, 12_001);
        var target = event(
                new UUID(0, 12_010),
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.FACILITY)));
        var passed = sourceAt(new UUID(0, 12_021), shared, "2026-01-31T00:00:00Z");
        var after = sourceAt(new UUID(0, 12_022), shared, "2026-03-01T00:00:00Z");
        var old = sourceAt(new UUID(0, 12_023), shared, "2025-10-01T00:00:00Z");
        var leadership = event(
                new UUID(0, 12_024),
                1,
                CandidateEventType.LEADERSHIP_CHANGE,
                "2026-01-29T00:00:00Z",
                "2026-01-30T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.LOCATION)));
        var undated = new CandidateEventFacts(
                new UUID(0, 12_025),
                1,
                1,
                1,
                CandidateEventType.NATURAL_DISASTER,
                null,
                null,
                CandidateEventFacts.TimeGranularity.UNKNOWN,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(anchor(shared, CandidateEntityRole.LOCATION)));
        for (var facts : List.of(passed, after, old, leadership, undated, target)) {
            factsStore.apply(UUID.randomUUID(), facts);
        }

        assertThat(poolReader.funnel(target, shared, null, false))
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("PASSED", 2L, "SOURCE_AFTER_TARGET", 1L, "OUTSIDE_TIME_WINDOW", 1L, "MISSING_TIME", 1L));
        assertThat(poolReader.funnel(target, shared, null, true))
                .as("provisional search ignores it")
                .isEmpty();

        drain(target.eventId());
        var stored =
                jdbc.sql("""
                SELECT funnel::text FROM candidate_search_runs WHERE target_event_id = :id
                ORDER BY target_generation DESC LIMIT 1
                """).param("id", target.eventId()).query(String.class).single();
        assertThat(stored)
                .contains(
                        "\"sql.PASSED\": 2",
                        "\"sql.MISSING_TIME\": 1",
                        "\"pool.union\": 2",
                        "\"policy.eligible\": 2",
                        "\"selected.search\": 2",
                        "\"anchors.confirmed\": 1")
                .doesNotContain("emptiedAt");
    }

    @Test
    void coarseGranularitySourceDoesNotConsumeThePerEntityLimit() {
        var shared = new UUID(0, 9_301);
        var target = event(
                new UUID(0, 9_310),
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.FACILITY)));
        var closest = sourceAt(new UUID(0, 9_321), shared, "2026-01-31T00:00:00Z");
        var yearly = new CandidateEventFacts(
                closest.eventId(),
                1,
                1,
                1,
                closest.eventType(),
                closest.timeStart(),
                closest.timeEndExclusive(),
                CandidateEventFacts.TimeGranularity.YEAR,
                closest.lifecycleStatus(),
                closest.consistencyStatus(),
                closest.identityStatus(),
                closest.entities());
        var eligible = sourceAt(new UUID(0, 9_322), shared, "2026-01-20T00:00:00Z");
        factsStore.apply(UUID.randomUUID(), target);
        factsStore.apply(UUID.randomUUID(), yearly);
        factsStore.apply(UUID.randomUUID(), eligible);

        assertThat(poolReader.findSources(target, shared, 1))
                .extracting(CandidateEventFacts::eventId)
                .containsExactly(eligible.eventId());
    }

    @Test
    void provisionalEventWithCanonicalAnchorStillEntersCandidateSearch() {
        var shared = new UUID(0, 9_351);
        // Not the same asset moving twice (excluded by candidate-entity-policy-v2).
        var sourceBase = event(
                new UUID(0, 9_352),
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.FACILITY)));
        var source = new CandidateEventFacts(
                sourceBase.eventId(),
                1,
                1,
                1,
                sourceBase.eventType(),
                sourceBase.timeStart(),
                sourceBase.timeEndExclusive(),
                sourceBase.timeGranularity(),
                sourceBase.lifecycleStatus(),
                sourceBase.consistencyStatus(),
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                List.of(
                        sourceBase.entities().getFirst(),
                        new CandidateEventFacts.EntityFact(
                                new UUID(0, 9_353), POLICY_KEY, 1, CandidateEntityRole.SUBJECT, true)));
        var target = event(
                new UUID(0, 9_354),
                1,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-02-03T00:00:00Z",
                "2026-02-04T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.ASSET)));

        factsStore.apply(UUID.randomUUID(), source);
        factsStore.apply(UUID.randomUUID(), target);

        assertThat(poolReader.findSources(target, shared, 10))
                .extracting(CandidateEventFacts::eventId)
                .contains(source.eventId());
        drain(target.eventId());
        assertThat(activeCandidateCount(target.eventId())).isEqualTo(1);
    }

    @Test
    void configSweepDirtiesEachCleanForeignTargetOnceAndLeavesDirtyTargets() {
        var pair = eligiblePair(new UUID(0, 9_401), new UUID(0, 9_402), new UUID(0, 9_403));
        var dirtyTarget = facts(
                new UUID(0, 9_404),
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2027-03-01T00:00:00Z",
                "2027-03-02T00:00:00Z");
        factsStore.apply(UUID.randomUUID(), pair.source());
        factsStore.apply(UUID.randomUUID(), pair.target());
        drain(pair.source().eventId(), pair.target().eventId());
        factsStore.apply(UUID.randomUUID(), dirtyTarget);
        jdbc.sql("""
                UPDATE candidate_target_state SET applied_config_generation = 1,
                    applied_config_fingerprint = :foreign
                WHERE target_event_id = :targetId
                """)
                .param("foreign", "cd".repeat(32))
                .param("targetId", pair.target().eventId())
                .update();
        var foreignBefore = revision(pair.target().eventId());
        var currentBefore = revision(pair.source().eventId());
        var dirtyBefore = revision(dirtyTarget.eventId());

        dirtyTargets.sweepUnapplied(configFingerprint(), 1);
        dirtyTargets.sweepUnapplied(configFingerprint(), 1);

        assertThat(revision(pair.target().eventId())).isEqualTo(foreignBefore + 1);
        assertThat(revision(pair.source().eventId())).isEqualTo(currentBefore);
        assertThat(revision(dirtyTarget.eventId())).isEqualTo(dirtyBefore);
    }

    @Test
    void concurrentFirstConfigurationActivationConvergesOnOneRow() throws Exception {
        var expectedFingerprint = configFingerprint();
        jdbc.sql("DELETE FROM candidate_configuration_state").update();
        var activator = (ApplicationRunner) context.getBean("candidateConfigurationActivator");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                ready.countDown();
                start.await();
                activator.run(new DefaultApplicationArguments(new String[0]));
                return null;
            });
            var second = executor.submit(() -> {
                ready.countDown();
                start.await();
                activator.run(new DefaultApplicationArguments(new String[0]));
                return null;
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }

        assertThat(jdbc.sql("SELECT count(*) FROM candidate_configuration_state")
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT config_fingerprint FROM candidate_configuration_state")
                        .query(String.class)
                        .single()
                        .strip())
                .isEqualTo(expectedFingerprint);
    }

    @Test
    void retentionDeletesOnlyInactiveRunDetails() {
        var shared = new UUID(0, 8_901);
        var target = event(
                new UUID(0, 8_911),
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-10T00:00:00Z",
                "2026-02-11T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.FACILITY)));
        var first = event(
                new UUID(0, 8_912),
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.LOCATION)));
        var second = event(
                new UUID(0, 8_913),
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-02-03T00:00:00Z",
                "2026-02-04T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.LOCATION)));
        factsStore.apply(UUID.randomUUID(), target);
        factsStore.apply(UUID.randomUUID(), first);
        drain(target.eventId());
        factsStore.apply(UUID.randomUUID(), withoutEntities(first, 2));
        factsStore.apply(UUID.randomUUID(), second);
        drain(target.eventId());

        var inactiveRun = inactiveRun(target.eventId());
        var activeRun = activeRun(target.eventId());
        jdbc.sql("""
                UPDATE candidate_search_runs SET created_at = CURRENT_TIMESTAMP - INTERVAL '200 days'
                WHERE run_id = :runId
                """).param("runId", inactiveRun).update();
        var activeDetails = selectionCount(activeRun);
        var outboxBefore = outboxCount();

        assertThat(retention.deleteExpiredDetails()).isPositive();

        assertThat(selectionCount(inactiveRun)).isZero();
        assertThat(selectionCount(activeRun)).isEqualTo(activeDetails);
        assertThat(count("candidate_search_runs", "run_id", inactiveRun)).isEqualTo(1);
        assertThat(activeRun(target.eventId())).isEqualTo(activeRun);
        assertThat(activeSource(target.eventId())).isEqualTo(second.eventId());
        assertThat(outboxCount()).isEqualTo(outboxBefore);
    }

    @Test
    void bothArrivalOrdersKeepTheSameAdjacentChain() {
        var taiwan = new UUID(0, 9_001);
        var fab = new UUID(0, 9_002);
        var chips = new UUID(0, 9_003);
        var flood = event(
                new UUID(0, 9_011),
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(taiwan, CandidateEntityRole.LOCATION)));
        var outage = event(
                new UUID(0, 9_012),
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-01-02T00:00:00Z",
                "2026-01-03T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(taiwan, CandidateEntityRole.LOCATION), anchor(fab, CandidateEntityRole.FACILITY)));
        var chipPrice = event(
                new UUID(0, 9_013),
                1,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-04T00:00:00Z",
                "2026-01-05T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(fab, CandidateEntityRole.ASSET), anchor(chips, CandidateEntityRole.ASSET)));
        var pcPrice = event(
                new UUID(0, 9_014),
                1,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-06T00:00:00Z",
                "2026-01-07T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(chips, CandidateEntityRole.ASSET)));
        var chain = List.of(flood, outage, chipPrice, pcPrice);
        var forward = projectChain(chain);
        purge(chain.stream().map(CandidateEventFacts::eventId).toList());
        var reverse = projectChain(List.of(pcPrice, chipPrice, outage, flood));

        var adjacent = Set.of(
                flood.eventId() + "|" + outage.eventId(),
                outage.eventId() + "|" + chipPrice.eventId(),
                chipPrice.eventId() + "|" + pcPrice.eventId());
        assertThat(forward).containsExactlyInAnyOrderElementsOf(adjacent);
        assertThat(reverse).containsExactlyInAnyOrderElementsOf(adjacent);
        assertThat(forward).doesNotContain(flood.eventId() + "|" + pcPrice.eventId());
    }

    @Test
    void unknownRoleIsStoredAndDoesNotCreateOverlap() {
        var shared = new UUID(0, 9_101);
        var source = event(
                new UUID(0, 9_111),
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(new CandidateEventFacts.EntityFact(shared, POLICY_KEY, 1, "SUPPLY_CHAIN", false)));
        var target = event(
                new UUID(0, 9_112),
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-03T00:00:00Z",
                "2026-02-04T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.FACILITY)));
        factsStore.apply(UUID.randomUUID(), source);
        factsStore.apply(UUID.randomUUID(), target);
        drain(target.eventId());

        assertThat(jdbc.sql("SELECT entity_role FROM candidate_event_entities WHERE event_id = :eventId")
                        .param("eventId", source.eventId())
                        .query(String.class)
                        .single())
                .isEqualTo("SUPPLY_CHAIN");
        assertThat(activeCandidateCount(target.eventId())).isZero();
    }

    @Test
    void duplicateBusinessKeyAndOutOfRangeScoreAreRejected() {
        var shared = new UUID(0, 9_201);
        var pair = eligiblePair(new UUID(0, 9_211), new UUID(0, 9_212), shared);
        factsStore.apply(UUID.randomUUID(), pair.source());
        factsStore.apply(UUID.randomUUID(), pair.target());
        drain(pair.target().eventId());

        assertThatThrownBy(() -> transactions.executeWithoutResult(status ->
                        jdbc.sql("""
                INSERT INTO causal_candidates (
                    candidate_id, source_event_id, target_event_id, search_version, status,
                    active_evaluation_fingerprint, active_run_id, lifecycle_version, activated_at, stale_at
                )
                SELECT gen_random_uuid(), source_event_id, target_event_id, search_version, 'STALE',
                       NULL, NULL, lifecycle_version, activated_at, CURRENT_TIMESTAMP
                FROM causal_candidates
                WHERE target_event_id = :targetId AND status = 'ACTIVE'
                """).param("targetId", pair.target().eventId()).update()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> transactions.executeWithoutResult(status ->
                        jdbc.sql("""
                UPDATE candidate_selection_results SET score = 1.5
                WHERE target_event_id = :targetId
                """).param("targetId", pair.target().eventId()).update()))
                .isInstanceOf(DataIntegrityViolationException.class);

        var otherTarget = facts(
                new UUID(0, 9_213),
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-04-01T00:00:00Z",
                "2026-04-02T00:00:00Z");
        factsStore.apply(UUID.randomUUID(), otherTarget);
        drain(otherTarget.eventId());
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> jdbc.sql("""
                UPDATE candidate_selection_results SET target_event_id = :otherTarget
                WHERE target_event_id = :targetId
                """)
                        .param("otherTarget", otherTarget.eventId())
                        .param("targetId", pair.target().eventId())
                        .update()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> jdbc.sql("""
                UPDATE causal_candidates SET active_run_id = :otherRun
                WHERE target_event_id = :targetId AND status = 'ACTIVE'
                """)
                        .param("otherRun", activeRun(otherTarget.eventId()))
                        .param("targetId", pair.target().eventId())
                        .update()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aRepeatedSelectionSourceNamesThePrimaryKey() {
        var shared = new UUID(0, 9_301);
        var pair = eligiblePair(new UUID(0, 9_311), new UUID(0, 9_312), shared);
        factsStore.apply(UUID.randomUUID(), pair.source());
        factsStore.apply(UUID.randomUUID(), pair.target());
        drain(pair.target().eventId());
        var runId = activeRun(pair.target().eventId());

        var failure = Assertions.catchThrowable(() -> transactions.executeWithoutResult(
                status -> jdbc.sql("""
                INSERT INTO candidate_selection_results (
                    run_id, source_event_id, target_event_id, selection_status, rank,
                    evaluation_fingerprint, source_event_facts_version,
                    source_membership_version, source_snapshot_version, source_facts_fingerprint,
                    score, temporal_proximity_score, entity_overlap_score, type_compatibility_score,
                    shared_entity_count, time_distance_seconds, reason_codes, origin
                )
                SELECT run_id, source_event_id, target_event_id, selection_status, rank + 100,
                       evaluation_fingerprint, source_event_facts_version,
                       source_membership_version, source_snapshot_version, source_facts_fingerprint,
                       score, temporal_proximity_score, entity_overlap_score, type_compatibility_score,
                       shared_entity_count, time_distance_seconds, reason_codes, origin
                FROM candidate_selection_results WHERE run_id = :runId
                """).param("runId", runId).update()));

        assertThat(failure).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(constraintName(failure)).isEqualTo("candidate_selection_results_pkey");
    }

    @Test
    void aTerminalDirtyTargetKeepsItsErrorAndRedriveMakesItRunnable() {
        var target = UUID.randomUUID();
        factsStore.apply(UUID.randomUUID(), candidate(target));
        var captured = revision(target);
        dirtyTargets.terminal(target, captured, "23505:candidate_selection_results_pkey");

        assertThat(dirty(target)).isFalse();
        assertThat(jdbc.sql("SELECT last_error_code FROM candidate_target_state WHERE target_event_id = :id")
                        .param("id", target)
                        .query(String.class)
                        .single())
                .isEqualTo("23505:candidate_selection_results_pkey");
        assertThat(dirtyTargets.redrive(target)).isTrue();
        assertThat(dirty(target)).isTrue();
        assertThat(dirtyTargets.redrive(target)).isFalse();
    }

    @Test
    void aTerminalFailureLeavesANewerRevisionRunnable() {
        var target = UUID.randomUUID();
        factsStore.apply(UUID.randomUUID(), candidate(target));
        jdbc.sql("""
                UPDATE candidate_target_state
                SET next_attempt_at = TIMESTAMP '2000-01-01 00:00:00+00'
                WHERE target_event_id = :id
                """).param("id", target).update();
        var claimed = dirtyTargets.claim(50).stream()
                .filter(item -> item.targetEventId().equals(target))
                .findFirst()
                .orElseThrow();
        var newer = jdbc.sql("""
                UPDATE candidate_target_state SET dirty_revision = dirty_revision + 1
                WHERE target_event_id = :id RETURNING dirty_revision
                """).param("id", target).query(Long.class).single();

        dirtyTargets.terminal(target, claimed.dirtyRevision(), "23505:candidate_selection_results_pkey");

        assertThat(newer).isGreaterThan(claimed.dirtyRevision());
        assertThat(dirty(target)).isTrue();
        assertThat(jdbc.sql("""
                SELECT processed_revision FROM candidate_target_state WHERE target_event_id = :id
                """).param("id", target).query(Long.class).single()).isEqualTo(claimed.dirtyRevision());
        assertThat(jdbc.sql("""
                SELECT last_error_code IS NULL FROM candidate_target_state WHERE target_event_id = :id
                """).param("id", target).query(Boolean.class).single())
                .isTrue();
        var rerun = dirtyTargets.claim(50).stream()
                .filter(item -> item.targetEventId().equals(target))
                .findFirst()
                .orElseThrow();
        assertThat(rerun.dirtyRevision()).isEqualTo(newer);
    }

    private static String constraintName(Throwable failure) {
        for (var current = failure; current != null; current = current.getCause()) {
            if (!(current instanceof SQLException sql) || sql.getMessage() == null) continue;
            var marker = "constraint \"";
            var start = sql.getMessage().indexOf(marker);
            if (start < 0) continue;
            var from = start + marker.length();
            var end = sql.getMessage().indexOf('"', from);
            if (end > from) return sql.getMessage().substring(from, end);
        }
        return null;
    }

    private List<String> projectChain(List<CandidateEventFacts> order) {
        order.forEach(facts -> factsStore.apply(UUID.randomUUID(), facts));
        drain(order.stream().map(CandidateEventFacts::eventId).toArray(UUID[]::new));
        return activePairs(order.stream().map(CandidateEventFacts::eventId).toList());
    }

    private void drain(UUID... targets) {
        var wanted = Set.of(targets);
        var fingerprint = configFingerprint();
        for (int attempt = 0; attempt < 8; attempt++) {
            if (wanted.stream().noneMatch(this::dirty)) return;
            jdbc.sql("""
                    UPDATE candidate_target_state
                    SET next_attempt_at = TIMESTAMP '2000-01-01 00:00:00+00'
                    WHERE target_event_id IN (:ids) AND dirty_revision > processed_revision
                    """).param("ids", wanted).update();
            for (var target : dirtyTargets.claim(50)) {
                if (!wanted.contains(target.targetEventId())) continue;
                transactions.executeWithoutResult(status -> {
                    generator.execute(target.targetEventId(), target.dirtyRevision());
                    dirtyTargets.processed(target.targetEventId(), target.dirtyRevision(), 1, fingerprint);
                });
            }
        }
        assertThat(wanted.stream().filter(this::dirty).toList()).isEmpty();
    }

    private void purge(Collection<UUID> ids) {
        transactions.executeWithoutResult(status -> {
            jdbc.sql("""
                    DELETE FROM candidate_discovery_channels
                    WHERE source_event_id IN (:ids) OR target_event_id IN (:ids)
                    """).param("ids", ids).update();
            jdbc.sql("""
                    DELETE FROM candidate_selection_results
                    WHERE source_event_id IN (:ids) OR target_event_id IN (:ids)
                    """).param("ids", ids).update();
            jdbc.sql("""
                    UPDATE candidate_target_state SET active_run_id = NULL
                    WHERE target_event_id IN (:ids)
                    """).param("ids", ids).update();
            jdbc.sql("""
                    DELETE FROM causal_candidates
                    WHERE source_event_id IN (:ids) OR target_event_id IN (:ids)
                    """).param("ids", ids).update();
            jdbc.sql("DELETE FROM candidate_search_runs WHERE target_event_id IN (:ids)")
                    .param("ids", ids)
                    .update();
            jdbc.sql("DELETE FROM candidate_target_state WHERE target_event_id IN (:ids)")
                    .param("ids", ids)
                    .update();
            jdbc.sql("DELETE FROM candidate_event_facts WHERE event_id IN (:ids)")
                    .param("ids", ids)
                    .update();
            jdbc.sql("DELETE FROM candidate_message_inbox WHERE event_id IN (:ids)")
                    .param("ids", ids)
                    .update();
        });
    }

    private CandidateEventFacts facts(UUID id, CandidateEventType type, String start, String end) {
        return event(
                id,
                1,
                type,
                start,
                end,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(ANCHOR, CandidateEntityRole.LOCATION)));
    }

    private CandidateEventFacts event(
            UUID id,
            long version,
            CandidateEventType type,
            String start,
            String end,
            CandidateEventFacts.LifecycleStatus lifecycle,
            List<CandidateEventFacts.EntityFact> entities) {
        return new CandidateEventFacts(
                id,
                version,
                version,
                version,
                type,
                Instant.parse(start),
                end == null ? null : Instant.parse(end),
                CandidateEventFacts.TimeGranularity.DAY,
                lifecycle,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                entities);
    }

    private static CandidateEventFacts.EntityFact anchor(UUID id, CandidateEntityRole role) {
        return new CandidateEventFacts.EntityFact(id, POLICY_KEY, 1, role, false);
    }

    private CandidateEventFacts withoutEntities(CandidateEventFacts facts, long version) {
        return event(
                facts.eventId(),
                version,
                facts.eventType(),
                facts.timeStart().toString(),
                facts.timeEndExclusive().toString(),
                facts.lifecycleStatus(),
                List.of());
    }

    private CandidateEventFacts sourceAt(UUID id, UUID shared, String end) {
        var ending = Instant.parse(end);
        return event(
                id,
                1,
                CandidateEventType.NATURAL_DISASTER,
                ending.minus(Duration.ofDays(1)).toString(),
                ending.toString(),
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                List.of(anchor(shared, CandidateEntityRole.LOCATION)));
    }

    private Pair eligiblePair(UUID sourceId, UUID targetId, UUID shared) {
        return new Pair(
                event(
                        sourceId,
                        1,
                        CandidateEventType.NATURAL_DISASTER,
                        "2026-02-01T00:00:00Z",
                        "2026-02-02T00:00:00Z",
                        CandidateEventFacts.LifecycleStatus.OCCURRED,
                        List.of(anchor(shared, CandidateEntityRole.LOCATION))),
                event(
                        targetId,
                        1,
                        CandidateEventType.INFRASTRUCTURE_FAILURE,
                        "2026-02-03T00:00:00Z",
                        "2026-02-04T00:00:00Z",
                        CandidateEventFacts.LifecycleStatus.OCCURRED,
                        List.of(anchor(shared, CandidateEntityRole.FACILITY))));
    }

    private String configFingerprint() {
        return jdbc.sql("SELECT config_fingerprint FROM candidate_configuration_state WHERE singleton")
                .query(String.class)
                .single()
                .strip();
    }

    private boolean dirty(UUID id) {
        return jdbc.sql("""
                SELECT dirty_revision > processed_revision FROM candidate_target_state
                WHERE target_event_id = :id
                """).param("id", id).query(Boolean.class).optional().orElse(false);
    }

    private long revision(UUID id) {
        return jdbc.sql("SELECT dirty_revision FROM candidate_target_state WHERE target_event_id = :id")
                .param("id", id)
                .query(Long.class)
                .single();
    }

    private long processedRevision(UUID id) {
        return jdbc.sql("SELECT processed_revision FROM candidate_target_state WHERE target_event_id = :id")
                .param("id", id)
                .query(Long.class)
                .single();
    }

    private long storedFactsVersion(UUID id) {
        return jdbc.sql("SELECT event_facts_version FROM candidate_event_facts WHERE event_id = :id")
                .param("id", id)
                .query(Long.class)
                .single();
    }

    private Instant storedEnd(UUID id) {
        return jdbc.sql("SELECT time_end_exclusive FROM candidate_event_facts WHERE event_id = :id")
                .param("id", id)
                .query(OffsetDateTime.class)
                .single()
                .toInstant();
    }

    private String storedFingerprint(UUID id) {
        return jdbc.sql("SELECT facts_fingerprint FROM candidate_event_facts WHERE event_id = :id")
                .param("id", id)
                .query(String.class)
                .single()
                .strip();
    }

    private List<String> activePairs(Collection<UUID> ids) {
        return jdbc.sql("""
                SELECT source_event_id::text || '|' || target_event_id::text
                FROM causal_candidates
                WHERE status = 'ACTIVE' AND target_event_id IN (:ids)
                ORDER BY 1
                """).param("ids", ids).query(String.class).list();
    }

    private UUID activeSource(UUID targetId) {
        return jdbc.sql("""
                SELECT source_event_id FROM causal_candidates
                WHERE target_event_id = :targetId AND status = 'ACTIVE'
                """).param("targetId", targetId).query(UUID.class).single();
    }

    private long activeCandidateCount(UUID targetId) {
        return jdbc.sql("""
                SELECT count(*) FROM causal_candidates
                WHERE target_event_id = :targetId AND status = 'ACTIVE'
                """).param("targetId", targetId).query(Long.class).single();
    }

    private String candidateStatus(UUID sourceId, UUID targetId) {
        return jdbc.sql("""
                SELECT status FROM causal_candidates
                WHERE source_event_id = :sourceId AND target_event_id = :targetId
                """)
                .param("sourceId", sourceId)
                .param("targetId", targetId)
                .query(String.class)
                .single();
    }

    private String invalidationReason(UUID sourceId, UUID targetId) {
        return jdbc.sql("""
                SELECT payload->>'reason' FROM outbox_events
                WHERE event_type = 'causal-candidate.invalidated'
                  AND payload->>'sourceEventId' = :sourceId
                  AND payload->>'targetEventId' = :targetId
                """)
                .param("sourceId", sourceId.toString())
                .param("targetId", targetId.toString())
                .query(String.class)
                .single();
    }

    private long payloadHasFactVersions(UUID targetId, String eventType) {
        return jdbc.sql("""
                SELECT count(*) FROM outbox_events
                WHERE event_type = :eventType
                  AND payload->>'targetEventId' = :targetId
                  AND payload->>'sourceEventFactsVersion' IS NOT NULL
                  AND payload->>'targetEventFactsVersion' IS NOT NULL
                  AND payload->>'sourceMembershipVersion' IS NOT NULL
                  AND payload->>'sourceSnapshotVersion' IS NOT NULL
                  AND payload->>'evaluationFingerprint' IS NOT NULL
                  AND payload->>'configGeneration' IS NOT NULL
                  AND payload->>'messageId' IS NOT NULL
                  AND payload->>'correlationId' IS NOT NULL
                  AND payload->>'causationId' IS NOT NULL
                  AND payload->>'schemaVersion' IS NOT NULL
                """)
                .param("eventType", eventType)
                .param("targetId", targetId.toString())
                .query(Long.class)
                .single();
    }

    private long selectedPayloadCount(UUID targetId) {
        return jdbc.sql("""
                SELECT count(*) FROM outbox_events
                WHERE aggregate_type = 'CAUSAL_CANDIDATE' AND event_type = 'causal-candidate.selected'
                  AND payload->>'targetEventId' = :targetId
                """)
                .param("targetId", targetId.toString())
                .query(Long.class)
                .single();
    }

    private long selectedPayloadCountForSource(UUID targetId, UUID sourceId) {
        return jdbc.sql("""
                SELECT count(*) FROM outbox_events
                WHERE aggregate_type = 'CAUSAL_CANDIDATE' AND event_type = 'causal-candidate.selected'
                  AND payload->>'targetEventId' = :targetId
                  AND payload->>'sourceEventId' = :sourceId
                """)
                .param("targetId", targetId.toString())
                .param("sourceId", sourceId.toString())
                .query(Long.class)
                .single();
    }

    private long targetSetManifestCount(UUID targetId) {
        return jdbc.sql("""
                SELECT count(*) FROM outbox_events
                WHERE aggregate_type = 'CAUSAL_CANDIDATE_TARGET_SET'
                  AND event_type = 'causal-candidate.target-selection-completed'
                  AND payload->>'targetEventId' = :targetId
                """)
                .param("targetId", targetId.toString())
                .query(Long.class)
                .single();
    }

    private int latestManifestSelectedCount(UUID targetId) {
        return jdbc.sql("""
                SELECT (payload->>'selectedCount')::integer FROM outbox_events
                WHERE event_type = 'causal-candidate.target-selection-completed'
                  AND payload->>'targetEventId' = :targetId
                ORDER BY created_at DESC, event_id DESC LIMIT 1
                """)
                .param("targetId", targetId.toString())
                .query(Integer.class)
                .single();
    }

    private UUID latestManifestRun(UUID targetId) {
        return jdbc.sql("""
                SELECT (payload->>'runId')::uuid FROM outbox_events
                WHERE event_type = 'causal-candidate.target-selection-completed'
                  AND payload->>'targetEventId' = :targetId
                ORDER BY created_at DESC, event_id DESC LIMIT 1
                """)
                .param("targetId", targetId.toString())
                .query(UUID.class)
                .single();
    }

    private static List<UUID> manifestSources(ObjectMapper json, String payload) {
        return json.readValue(payload, CandidateTargetSet.class).pairs().stream()
                .map(CandidateTargetSetPair::sourceEventId)
                .toList();
    }

    private int latestManifestRank(UUID targetId, UUID sourceId) {
        return latestManifestCandidateLong(targetId, sourceId, "rank").intValue();
    }

    private long latestManifestLifecycleVersion(UUID targetId, UUID sourceId) {
        return latestManifestCandidateLong(targetId, sourceId, "lifecycleVersion");
    }

    private long latestManifestSourceFactsVersion(UUID targetId, UUID sourceId) {
        return latestManifestCandidateLong(targetId, sourceId, "sourceEventFactsVersion");
    }

    private Long latestManifestCandidateLong(UUID targetId, UUID sourceId, String field) {
        return jdbc.sql("""
                SELECT (item->>:field)::bigint
                FROM outbox_events event
                CROSS JOIN LATERAL jsonb_array_elements(event.payload->'pairs') item
                WHERE event.event_type = 'causal-candidate.target-selection-completed'
                  AND event.payload->>'targetEventId' = :targetId
                  AND item->>'sourceEventId' = :sourceId
                ORDER BY event.created_at DESC, event.event_id DESC LIMIT 1
                """)
                .param("field", field)
                .param("targetId", targetId.toString())
                .param("sourceId", sourceId.toString())
                .query(Long.class)
                .single();
    }

    private UUID inactiveRun(UUID targetId) {
        return jdbc.sql("""
                SELECT run_id FROM candidate_search_runs
                WHERE target_event_id = :targetId
                  AND run_id IS DISTINCT FROM (
                      SELECT active_run_id FROM candidate_target_state WHERE target_event_id = :targetId
                  )
                """).param("targetId", targetId).query(UUID.class).single();
    }

    private UUID activeRun(UUID targetId) {
        return jdbc.sql("SELECT active_run_id FROM candidate_target_state WHERE target_event_id = :targetId")
                .param("targetId", targetId)
                .query(UUID.class)
                .single();
    }

    private long selectionCount(UUID runId) {
        return jdbc.sql("SELECT count(*) FROM candidate_selection_results WHERE run_id = :runId")
                .param("runId", runId)
                .query(Long.class)
                .single();
    }

    private long outboxCount() {
        return jdbc.sql("SELECT count(*) FROM outbox_events WHERE aggregate_type = 'CAUSAL_CANDIDATE'")
                .query(Long.class)
                .single();
    }

    private long count(String table, String column, UUID value) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE " + column + " = :value")
                .param("value", value)
                .query(Long.class)
                .single();
    }

    private record Pair(CandidateEventFacts source, CandidateEventFacts target) {}
}
