package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathCompleted;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathOrchestration;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathRequest;
import dev.vlfors.chainnews.causality.internal.application.analysis.FinalizeCausalPath;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessCausalPathLeg;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessCausalPathPlanning;
import dev.vlfors.chainnews.causality.internal.application.analysis.ScheduleCausalPath;
import dev.vlfors.chainnews.causality.internal.application.port.CausalPathWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.MechanismLegReviewer;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPathReader;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(
        properties = {
            "chainnews.causality.mediated-path-orchestration.enabled=false",
            "chainnews.validation.mediated-paths-enabled=true",
            "chainnews.ingestion.outbox.enabled=true"
        })
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CausalPathOrchestrationPersistenceIT {
    @Autowired
    CausalPathWorkStore store;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ObjectMapper json;

    @Autowired
    MediatedCausalPathReader paths;

    @Autowired
    Driver neo4j;

    private final Instant now = Instant.parse("2026-01-01T00:00:00Z");

    @BeforeEach
    void clean() {
        jdbc.sql("DELETE FROM outbox_events WHERE aggregate_type='CausalPathJob'")
                .update();
        jdbc.sql("DELETE FROM causal_path_alternative_legs").update();
        jdbc.sql("DELETE FROM causal_path_alternatives").update();
        jdbc.sql("DELETE FROM causal_path_jobs").update();
        jdbc.sql("DELETE FROM causal_path_leg_work").update();
        try (var session = neo4j.session()) {
            session.run("MATCH (s:MechanismStep) DETACH DELETE s").consume();
            session.run("MATCH (p:CausalPath) DETACH DELETE p").consume();
        }
    }

    @Test
    void restartRedeliveryAndChangedLegReplayConvergeAndRevokeWithoutCompressedRelation() {
        var relationsBefore = jdbc.sql("SELECT count(*) FROM event_relations")
                .query(Long.class)
                .single();
        var source = new UUID(0, 101);
        var middle = new UUID(0, 102);
        var target = new UUID(0, 103);
        try (var session = neo4j.session()) {
            session.run(
                            "UNWIND $ids AS id MERGE (:Event {eventId:id})",
                            Map.of("ids", List.of(source.toString(), middle.toString(), target.toString())))
                    .consume();
        }
        var pathId = UUID.nameUUIDFromBytes(
                ("production-mediated-path-v1|" + source + "|" + target).getBytes(StandardCharsets.UTF_8));
        var workflow = new ScheduleCausalPath(store, () -> now);
        var reviewer = new RecordingReviewer();
        var planning = new ProcessCausalPathPlanning(
                store,
                request -> List.of(alternative(request, source, middle, target)),
                () -> now,
                Duration.ofMinutes(1),
                Duration.ofSeconds(1),
                3);
        var review =
                new ProcessCausalPathLeg(store, reviewer, () -> now, Duration.ofMinutes(1), Duration.ofSeconds(1), 3);
        var finalize = new FinalizeCausalPath(store, () -> now, Duration.ofMinutes(1));

        var first = request(source, target, "1".repeat(64));
        assertThat(workflow.schedule(first)).isEqualTo(CausalPathOrchestration.ScheduleOutcome.SCHEDULED);
        assertThat(workflow.schedule(first)).isEqualTo(CausalPathOrchestration.ScheduleOutcome.DUPLICATE);
        assertThat(planning.runOnce()).isEqualTo(ProcessCausalPathPlanning.Outcome.PLANNED);

        // A new worker instance resumes the durable queues after the planning process disappears.
        var restartedReview =
                new ProcessCausalPathLeg(store, reviewer, () -> now, Duration.ofMinutes(1), Duration.ofSeconds(1), 3);
        assertThat(restartedReview.runOnce()).isEqualTo(ProcessCausalPathLeg.Outcome.COMPLETED);
        assertThat(restartedReview.runOnce()).isEqualTo(ProcessCausalPathLeg.Outcome.COMPLETED);
        // A finalizer that dies after claiming is recovered when its lease expires.
        assertThat(store.claimFinalization(now, Duration.ofSeconds(1))).isPresent();
        var recoveredFinalize = new FinalizeCausalPath(store, () -> now.plusSeconds(2), Duration.ofMinutes(1));
        assertThat(recoveredFinalize.runOnce()).isEqualTo(FinalizeCausalPath.Outcome.COMPLETED);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(paths.find(pathId))
                    .get()
                    .extracting(MediatedCausalPath::status)
                    .isEqualTo(MediatedCausalPath.Status.ACTIVE);
            assertThat(graphPathCount(pathId)).isEqualTo(1L);
        });

        var second = request(source, target, "2".repeat(64));
        assertThat(workflow.schedule(second)).isEqualTo(CausalPathOrchestration.ScheduleOutcome.SCHEDULED);
        assertThat(planning.runOnce()).isEqualTo(ProcessCausalPathPlanning.Outcome.PLANNED);
        // The unchanged first leg is already terminal and is not reviewed again.
        assertThat(review.runOnce()).isEqualTo(ProcessCausalPathLeg.Outcome.COMPLETED);
        assertThat(review.runOnce()).isEqualTo(ProcessCausalPathLeg.Outcome.IDLE);
        assertThat(finalize.runOnce()).isEqualTo(FinalizeCausalPath.Outcome.COMPLETED);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(paths.find(pathId))
                        .get()
                        .extracting(MediatedCausalPath::pathVersion)
                        .isEqualTo(2L));

        var third = request(source, target, "3".repeat(64));
        assertThat(workflow.schedule(third)).isEqualTo(CausalPathOrchestration.ScheduleOutcome.SCHEDULED);
        assertThat(planning.runOnce()).isEqualTo(ProcessCausalPathPlanning.Outcome.PLANNED);
        assertThat(review.runOnce()).isEqualTo(ProcessCausalPathLeg.Outcome.COMPLETED);
        assertThat(finalize.runOnce()).isEqualTo(FinalizeCausalPath.Outcome.NO_CONFIRMED_PATH);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(paths.find(pathId)).get().satisfies(path -> {
                assertThat(path.pathVersion()).isEqualTo(3L);
                assertThat(path.status()).isEqualTo(MediatedCausalPath.Status.REVOKED);
            });
            assertThat(graphPathCount(pathId)).isZero();
        });

        assertThat(reviewer.calls())
                .containsEntry("a".repeat(64), 1)
                .containsEntry("b".repeat(64), 1)
                .containsEntry("c".repeat(64), 1)
                .containsEntry("d".repeat(64), 1);
        var messages = jdbc.sql("""
                SELECT payload::text FROM outbox_events WHERE aggregate_type='CausalPathJob'
                ORDER BY aggregate_version
                """).query(String.class).list().stream()
                .map(value -> json.readValue(value, CausalPathCompleted.class))
                .toList();
        assertThat(messages).extracting(CausalPathCompleted::pathVersion).containsExactly(1L, 2L, 3L);
        assertThat(messages)
                .extracting(CausalPathCompleted::status)
                .containsExactly(
                        CausalPathCompleted.Status.ACTIVE,
                        CausalPathCompleted.Status.ACTIVE,
                        CausalPathCompleted.Status.REVOKED);
        assertThat(messages)
                .extracting(CausalPathCompleted::pathId)
                .containsOnly(messages.getFirst().pathId());
        assertThat(jdbc.sql("SELECT count(*) FROM event_relations")
                        .query(Long.class)
                        .single())
                .isEqualTo(relationsBefore);
    }

    private long graphPathCount(UUID pathId) {
        try (var session = neo4j.session()) {
            return session.run(
                            "MATCH (p:CausalPath {pathId:$id}) RETURN count(p) AS count",
                            Map.of("id", pathId.toString()))
                    .single()
                    .get("count")
                    .asLong();
        }
    }

    @Test
    void pathAlternativeRejectsDuplicateVerticesAndBrokenOrReversedLegs() {
        var a = new UUID(0, 1);
        var b = new UUID(0, 2);
        var c = new UUID(0, 3);
        var first = leg(1, a, b, new UUID(0, 11), "a".repeat(64));
        var reversed = leg(2, c, b, new UUID(0, 12), "b".repeat(64));
        Assertions.assertThatThrownBy(() -> new CausalPathWorkStore.PathAlternative(
                        1, List.of(a, b, c), List.of(first, reversed), "f".repeat(64)))
                .isInstanceOf(IllegalArgumentException.class);
        Assertions.assertThatThrownBy(() -> new CausalPathWorkStore.PathAlternative(
                        1,
                        List.of(a, b, a),
                        List.of(first, leg(2, b, a, new UUID(0, 13), "c".repeat(64))),
                        "e".repeat(64)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void persistingAPlanKeepsTheSixteenHighestRankedAlternatives() {
        var source = new UUID(0, 351);
        var target = new UUID(0, 352);
        var request = request(source, target, "3".repeat(64));
        var jobId = UUID.randomUUID();
        assertThat(store.enqueue(jobId, request, now)).isTrue();
        var claim = store.claimPlanning(now, Duration.ofMinutes(1)).orElseThrow();
        var alternatives = IntStream.rangeClosed(1, 17)
                .mapToObj(rank -> {
                    var middle = new UUID(1, rank);
                    return new CausalPathWorkStore.PathAlternative(
                            rank,
                            List.of(source, middle, target),
                            List.of(
                                    leg(1, source, middle, UUID.randomUUID(), "%064x".formatted(rank * 2)),
                                    leg(2, middle, target, UUID.randomUUID(), "%064x".formatted(rank * 2 + 1))),
                            "%064x".formatted(rank));
                })
                .toList();

        store.savePlan(claim, alternatives.reversed(), now);

        var ranks = jdbc.sql("""
                SELECT retrieval_rank FROM causal_path_alternatives
                WHERE job_id = :jobId ORDER BY alternative_index
                """).param("jobId", jobId).query(Integer.class).list();
        assertThat(ranks)
                .containsExactlyElementsOf(IntStream.rangeClosed(1, 16).boxed().toList());
    }

    @Test
    void transientPlanningFailureUsesDurableBackoffAndRetriesOnlyWhenAvailable() {
        var current = new AtomicReference<>(now);
        var source = new UUID(0, 401);
        var target = new UUID(0, 402);
        var request = request(source, target, "4".repeat(64));
        var workflow = new ScheduleCausalPath(store, current::get);
        var calls = new AtomicInteger();
        var planning = new ProcessCausalPathPlanning(
                store,
                ignored -> {
                    if (calls.incrementAndGet() == 1) throw new IllegalStateException("transient");
                    return List.of();
                },
                current::get,
                Duration.ofMinutes(1),
                Duration.ofSeconds(5),
                3);

        assertThat(workflow.schedule(request)).isEqualTo(CausalPathOrchestration.ScheduleOutcome.SCHEDULED);
        assertThat(planning.runOnce()).isEqualTo(ProcessCausalPathPlanning.Outcome.RETRY_SCHEDULED);
        assertThat(planning.runOnce()).isEqualTo(ProcessCausalPathPlanning.Outcome.IDLE);
        current.set(now.plusSeconds(5));
        assertThat(planning.runOnce()).isEqualTo(ProcessCausalPathPlanning.Outcome.PLANNED);
        assertThat(calls).hasValue(2);
        assertThat(jdbc.sql("SELECT status FROM causal_path_jobs WHERE material_fingerprint=:fingerprint")
                        .param("fingerprint", request.materialFingerprint())
                        .query(String.class)
                        .single())
                .isEqualTo("NO_PATH");
    }

    @Test
    void sharedLegIsReviewedOnceAndRejectedAlternativeStopsBeforeItsRemainingLegs() {
        var source = new UUID(0, 501);
        var shared = new UUID(0, 502);
        var weakMiddle = new UUID(0, 503);
        var target = new UUID(0, 504);
        var request = request(source, target, "5".repeat(64));
        var first = new CausalPathWorkStore.PathAlternative(
                1,
                List.of(source, shared, weakMiddle, target),
                List.of(
                        leg(1, source, shared, new UUID(0, 511), "a".repeat(64)),
                        leg(2, shared, weakMiddle, new UUID(0, 512), "d".repeat(64)),
                        leg(3, weakMiddle, target, new UUID(0, 513), "f".repeat(64))),
                "1".repeat(64));
        var second = new CausalPathWorkStore.PathAlternative(
                2,
                List.of(source, shared, target),
                List.of(
                        leg(1, source, shared, new UUID(0, 511), "a".repeat(64)),
                        leg(2, shared, target, new UUID(0, 514), "e".repeat(64))),
                "2".repeat(64));
        var reviewer = new RecordingReviewer();
        var workflow = new ScheduleCausalPath(store, () -> now);
        var planning = new ProcessCausalPathPlanning(
                store, ignored -> List.of(first, second), () -> now, Duration.ofMinutes(1), Duration.ofSeconds(1), 3);
        var review =
                new ProcessCausalPathLeg(store, reviewer, () -> now, Duration.ofMinutes(1), Duration.ofSeconds(1), 3);

        assertThat(workflow.schedule(request)).isEqualTo(CausalPathOrchestration.ScheduleOutcome.SCHEDULED);
        assertThat(planning.runOnce()).isEqualTo(ProcessCausalPathPlanning.Outcome.PLANNED);
        assertThat(review.runOnce()).isEqualTo(ProcessCausalPathLeg.Outcome.COMPLETED);
        assertThat(review.runOnce()).isEqualTo(ProcessCausalPathLeg.Outcome.COMPLETED);
        assertThat(review.runOnce()).isEqualTo(ProcessCausalPathLeg.Outcome.COMPLETED);
        assertThat(review.runOnce()).isEqualTo(ProcessCausalPathLeg.Outcome.IDLE);

        assertThat(reviewer.calls())
                .containsEntry("a".repeat(64), 1)
                .containsEntry("d".repeat(64), 1)
                .containsEntry("e".repeat(64), 1)
                .doesNotContainKey("f".repeat(64));
        assertThat(new FinalizeCausalPath(store, () -> now, Duration.ofMinutes(1)).runOnce())
                .isEqualTo(FinalizeCausalPath.Outcome.COMPLETED);
    }

    @Test
    void exhaustedLegFailureBlocksTechnicallyInsteadOfBecomingNoPath() {
        var source = new UUID(0, 601);
        var middle = new UUID(0, 602);
        var target = new UUID(0, 603);
        var request = request(source, target, "6".repeat(64));
        var workflow = new ScheduleCausalPath(store, () -> now);
        var planning = new ProcessCausalPathPlanning(
                store,
                ignored -> List.of(new CausalPathWorkStore.PathAlternative(
                        1,
                        List.of(source, middle, target),
                        List.of(
                                leg(1, source, middle, new UUID(0, 611), "b".repeat(64)),
                                leg(2, middle, target, new UUID(0, 612), "c".repeat(64))),
                        "3".repeat(64))),
                () -> now,
                Duration.ofMinutes(1),
                Duration.ofSeconds(1),
                1);
        var review = new ProcessCausalPathLeg(
                store,
                ignored -> {
                    throw new IllegalStateException("provider unavailable");
                },
                () -> now,
                Duration.ofMinutes(1),
                Duration.ofSeconds(1),
                1);

        assertThat(workflow.schedule(request)).isEqualTo(CausalPathOrchestration.ScheduleOutcome.SCHEDULED);
        assertThat(planning.runOnce()).isEqualTo(ProcessCausalPathPlanning.Outcome.PLANNED);
        assertThat(review.runOnce()).isEqualTo(ProcessCausalPathLeg.Outcome.RETRY_SCHEDULED);
        assertThat(new FinalizeCausalPath(store, () -> now, Duration.ofMinutes(1)).runOnce())
                .isEqualTo(FinalizeCausalPath.Outcome.IDLE);
        assertThat(jdbc.sql("SELECT status FROM causal_path_jobs WHERE material_fingerprint=:fingerprint")
                        .param("fingerprint", request.materialFingerprint())
                        .query(String.class)
                        .single())
                .isEqualTo("TECHNICAL_BLOCKED");
    }

    private CausalPathWorkStore.PathAlternative alternative(
            CausalPathRequest request, UUID source, UUID middle, UUID target) {
        var suffix = request.materialFingerprint().substring(0, 1);
        var secondFingerprint = switch (suffix) {
            case "1" -> "b";
            case "2" -> "c";
            default -> "d";
        };
        return new CausalPathWorkStore.PathAlternative(
                1,
                List.of(source, middle, target),
                List.of(
                        leg(1, source, middle, new UUID(0, 201), "a".repeat(64)),
                        leg(
                                2,
                                middle,
                                target,
                                new UUID(0, 202 + Integer.parseInt(suffix)),
                                secondFingerprint.repeat(64))),
                suffix.repeat(64));
    }

    private static CausalPathWorkStore.Leg leg(
            int position, UUID source, UUID target, UUID candidate, String fingerprint) {
        return new CausalPathWorkStore.Leg(position, source, target, candidate, fingerprint);
    }

    private static CausalPathRequest request(UUID source, UUID target, String fingerprint) {
        return new CausalPathRequest(
                UUID.nameUUIDFromBytes(fingerprint.getBytes(StandardCharsets.UTF_8)),
                new CausalPathRequest.Endpoint(source, 1, 1),
                new CausalPathRequest.Endpoint(target, 1, 1),
                fingerprint,
                new UUID(0, 301),
                new UUID(0, 302));
    }

    private static final class RecordingReviewer implements MechanismLegReviewer {
        private final Map<String, Integer> calls = new LinkedHashMap<>();

        @Override
        public Result review(CausalPathWorkStore.Leg leg) {
            calls.merge(leg.materialFingerprint(), 1, Integer::sum);
            var rejected = leg.materialFingerprint().startsWith("d");
            return new Result.Completed(new CausalPathWorkStore.LegVerdict(
                    UUID.nameUUIDFromBytes(leg.materialFingerprint().getBytes(StandardCharsets.UTF_8)),
                    rejected
                            ? CausalPathWorkStore.LegVerdict.Outcome.REJECTED
                            : CausalPathWorkStore.LegVerdict.Outcome.ACCEPTED,
                    rejected ? "HYPOTHESIZED" : "SUPPORTED",
                    List.of("candidate:" + leg.candidateId(), "review:" + leg.materialFingerprint())));
        }

        Map<String, Integer> calls() {
            return Map.copyOf(calls);
        }
    }
}
