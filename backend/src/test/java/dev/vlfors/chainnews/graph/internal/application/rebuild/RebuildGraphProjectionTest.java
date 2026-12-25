package dev.vlfors.chainnews.graph.internal.application.rebuild;

import dev.vlfors.chainnews.causality.modelreviews.CausalModelReviewExport;
import dev.vlfors.chainnews.events.graphprojection.*;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;
import dev.vlfors.chainnews.graph.internal.application.port.GraphRebuildStore;
import dev.vlfors.chainnews.graph.internal.application.port.HypothesisClaimQuotes;
import dev.vlfors.chainnews.graph.internal.application.port.ProjectionNotificationBarrier;
import dev.vlfors.chainnews.graph.internal.application.port.ReplayProgress;
import dev.vlfors.chainnews.graph.internal.application.projection.*;
import dev.vlfors.chainnews.validation.acceptedrelations.*;
import dev.vlfors.chainnews.validation.hypotheses.RelationHypothesisExport;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RebuildGraphProjectionTest {
    private static final UUID RUN = UUID.fromString("00000000-0000-0000-0000-000000000099");
    private final List<String> calls = new ArrayList<>();
    private final OrderedStore store = new OrderedStore(calls);
    private final RecordingRebuilds rebuilds = new RecordingRebuilds(calls);

    @Test
    void opensRelationExportFirstRecordsWatermarksAndProjectsEventsBeforeRelations() {
        store.counts = new GraphProjectionStore.OwnedCounts(1, 1);

        var result = rebuild(List.of(relation("ACTIVE"))).rebuild(100);

        assertThat(result).isEqualTo(new RebuildGraphProjection.Result(RUN, 1, 1));
        assertThat(calls)
                .containsExactly(
                        "acquire",
                        "open relations",
                        "open events",
                        "exports events-1@wm-events relations-1@wm-relations",
                        "clear",
                        "schema",
                        "read events",
                        "event",
                        "page EVENTS 0 1 fp-events",
                        "read events",
                        "page EVENTS 1 0 fp-events",
                        "read relations",
                        "relation",
                        "page RELATIONS 0 1 fp-relations",
                        "read relations",
                        "page RELATIONS 1 0 fp-relations",
                        "page PATHS 0 0 e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                        "replay 1/1 to {event-graph-snapshot.changed.v1/0=7}",
                        "close events",
                        "close relations");
    }

    @Test
    void rebuildProjectsActivePathSeparatelyWithoutCreatingAnEndToEndRelation() {
        store.counts = new GraphProjectionStore.OwnedCounts(1, 0);
        store.pathCount = 1;
        var path = mediatedPath();
        store.pathFingerprint = ProjectGraphChanges.sha256(path.pathId() + ":" + path.materialFingerprint() + "\n");

        rebuild(List.of(), List.of(path)).rebuild(100);

        assertThat(store.projectedPath.pathId()).isEqualTo(path.pathId());
        assertThat(store.projectedRelation).isNull();
        assertThat(calls)
                .containsSubsequence(
                        "read paths", "path", "page PATHS 0 1 fp-paths", "read paths", "page PATHS 1 0 fp-paths");
    }

    @Test
    void rebuildPreservesExplicitMediationMetadata() {
        store.counts = new GraphProjectionStore.OwnedCounts(1, 1);
        var base = relation("ACTIVE");
        var mediated = new EventRelationView(
                base.relationId(),
                base.relationVersion(),
                base.hypothesisId(),
                base.sourceEventId(),
                base.targetEventId(),
                base.relationType(),
                base.status(),
                base.decisionId(),
                base.decisionVersion(),
                base.analysisId(),
                base.supportScore(),
                base.scoreKind(),
                base.scoringPolicyVersion(),
                base.decisionPolicyVersion(),
                base.validFrom(),
                base.validUntil(),
                base.supersedesVersion(),
                base.evidenceLevel(),
                base.finalVerdictVersion(),
                "MEDIATED");

        rebuild(List.of(mediated)).rebuild(100);

        assertThat(store.projectedRelation.mediation()).isEqualTo("MEDIATED");
        assertThat(store.projectedRelation.relationType()).isEqualTo("CAUSES");
    }

    @Test
    void countMismatchFailsRunClosesExportsAndNeverStartsReplay() {
        store.counts = new GraphProjectionStore.OwnedCounts(1, 0);

        assertThatThrownBy(() -> rebuild(List.of(relation("ACTIVE"))).rebuild(100))
                .isInstanceOf(GraphRebuildInvariantException.class);
        assertThat(calls)
                .contains("fail COUNT_MISMATCH")
                .noneMatch(call -> call.startsWith("replay"))
                .endsWith("close events", "close relations");
    }

    @Test
    void missingEndpointDuringRelationPhaseFailsRun() {
        store.relationFailure = new IllegalStateException("relation Event endpoint is missing");

        assertThatThrownBy(() -> rebuild(List.of(relation("ACTIVE"))).rebuild(100))
                .isInstanceOf(IllegalStateException.class);
        assertThat(calls).contains("fail REBUILD_FAILED").endsWith("close events", "close relations");
    }

    @Test
    void failureToOpenEventExportClosesAlreadyOpenedRelationExport() {
        eventsOpenFailure = new IllegalStateException("too many open exports");

        assertThatThrownBy(() -> rebuild(List.of()).rebuild(100)).isInstanceOf(IllegalStateException.class);
        assertThat(calls).containsExactly("acquire", "open relations", "fail REBUILD_FAILED", "close relations");
    }

    @Test
    void failingToOpenReviewSnapshotClosesHypothesisSnapshot() {
        var reviews = mock(CausalModelReviewExport.class);
        var hypotheses = mock(RelationHypothesisExport.class);
        when(hypotheses.open())
                .thenReturn(new RelationHypothesisExport.Handle("hypotheses", "wm", Instant.EPOCH, Instant.MAX));
        var failure = new IllegalStateException("review connection pool exhausted");
        when(reviews.open()).thenThrow(failure);

        assertThatThrownBy(() -> rebuild(List.of(), ProjectionNotificationBarrier.NO_OP, reviews, hypotheses)
                        .rebuild(100))
                .isSameAs(failure);

        verify(hypotheses).close("hypotheses");
    }

    @Test
    void readsReviewsOnlyForTheCurrentHypothesisPage() {
        var pending = hypothesis(UUID.randomUUID());
        var unreviewed = hypothesis(UUID.randomUUID());
        var reviewId = UUID.randomUUID();
        var review = new CausalModelReviewExport.Item(
                reviewId,
                pending.hypothesisId(),
                pending.candidateId(),
                pending.sourceEventId(),
                pending.targetEventId(),
                "TERRA",
                "terra",
                "a".repeat(64),
                1,
                "LLM_UNRESOLVED",
                null,
                0.6,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                null,
                null,
                null,
                null,
                Instant.EPOCH,
                true);
        var hypotheses = mock(RelationHypothesisExport.class);
        when(hypotheses.open())
                .thenReturn(new RelationHypothesisExport.Handle("hypotheses", "wm", Instant.EPOCH, Instant.MAX));
        when(hypotheses.read("hypotheses", null, 1))
                .thenReturn(new RelationHypothesisExport.Page("hypotheses", "wm", List.of(pending), "next"));
        when(hypotheses.read("hypotheses", "next", 1))
                .thenReturn(new RelationHypothesisExport.Page("hypotheses", "wm", List.of(unreviewed), null));
        var reviews = mock(CausalModelReviewExport.class);
        when(reviews.open())
                .thenReturn(new CausalModelReviewExport.Handle("reviews", "wm", Instant.EPOCH, Instant.MAX));
        when(reviews.findInSnapshot("reviews", List.of(pending.hypothesisId())))
                .thenReturn(Map.of(pending.hypothesisId(), review));
        when(reviews.findInSnapshot("reviews", List.of(unreviewed.hypothesisId())))
                .thenReturn(Map.of());
        store.counts = new GraphProjectionStore.OwnedCounts(1, 0, 3, 0, 2);

        rebuild(List.of(), ProjectionNotificationBarrier.NO_OP, reviews, hypotheses)
                .rebuild(1);

        assertThat(store.projectedHypotheses)
                .extracting(GraphProjectionStore.HypothesisProjection::status)
                .containsExactly("PENDING_SOL", "DEFERRED");
        assertThat(store.projectedHypotheses)
                .extracting(GraphProjectionStore.HypothesisProjection::lastReviewId)
                .containsExactly(reviewId, null);
        verify(reviews).close("reviews");
        verify(hypotheses).close("hypotheses");
    }

    @Test
    void lostLeaseStopsRunWithoutTouchingNewHolder() {
        rebuilds.loseLeaseOnPage = true;

        assertThatThrownBy(() -> rebuild(List.of()).rebuild(100)).isInstanceOf(GraphRebuildLeaseException.class);
        assertThat(calls).contains("fail LEASE_LOST").noneMatch(call -> call.startsWith("replay"));
    }

    @Test
    void inactiveRelationInActiveExportIsContractViolation() {
        assertThatThrownBy(() -> rebuild(List.of(relation("REVOKED"))).rebuild(100))
                .isInstanceOf(GraphProjectionContractException.class);
        assertThat(calls).contains("fail CONTRACT").doesNotContain("relation");
    }

    @Test
    void fingerprintCheckIgnoresItemOrderWithinPagesAndBarrierCoversOnlyTheRebuildWindow() {
        store.counts = new GraphProjectionStore.OwnedCounts(1, 4);
        var first = relation("ACTIVE", "00000000-0000-0000-0000-0000000000a1");
        var second = relation("ACTIVE", "00000000-0000-0000-0000-0000000000a2");
        var third = relation("ACTIVE", "80000000-0000-0000-0000-0000000000a3");
        var fourth = relation("ACTIVE", "f0000000-0000-0000-0000-0000000000a4");
        var relations = List.of(second, first, fourth, third);
        store.fingerprints = new GraphProjectionStore.OwnedFingerprints(
                sortedHash(List.of(EVENT + ":" + "b".repeat(64))),
                sortedHash(relations.stream()
                        .map(it -> it.relationId() + ":" + ProjectGraphChanges.fingerprint(it))
                        .toList()));
        var windows = new ArrayList<String>();

        var result = rebuild(relations, (since, until) -> windows.add(since + ".." + until))
                .rebuild(2);

        assertThat(result.relations()).isEqualTo(4);
        assertThat(windows).containsExactly(Instant.EPOCH + ".." + Instant.EPOCH);
    }

    @Test
    void fingerprintMismatchFailsRun() {
        store.counts = new GraphProjectionStore.OwnedCounts(1, 0);
        store.fingerprints = new GraphProjectionStore.OwnedFingerprints("0".repeat(64), sortedHash(List.of()));

        assertThatThrownBy(() -> rebuild(List.of()).rebuild(100)).isInstanceOf(GraphRebuildInvariantException.class);
        assertThat(calls).contains("fail COUNT_MISMATCH").noneMatch(call -> call.startsWith("replay"));
    }

    @Test
    void unpublishedOutboxFailsRunBeforeReplayCapture() {
        store.counts = new GraphProjectionStore.OwnedCounts(1, 0);

        assertThatThrownBy(() -> rebuild(List.of(), (since, until) -> {
                            throw new GraphProjectionNotReadyException("OUTBOX_TIMEOUT");
                        })
                        .rebuild(100))
                .isInstanceOf(GraphProjectionNotReadyException.class);
        assertThat(calls).contains("fail OUTBOX_NOT_PUBLISHED").noneMatch(call -> call.startsWith("replay"));
    }

    private static String sortedHash(List<String> lines) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            lines.stream().sorted().forEach(line -> digest.update((line + "\n").getBytes(StandardCharsets.UTF_8)));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static final UUID EVENT = UUID.fromString("00000000-0000-0000-0000-000000000021");
    private RuntimeException eventsOpenFailure;

    private RebuildGraphProjection rebuild(List<EventRelationView> relationItems) {
        return rebuild(relationItems, ProjectionNotificationBarrier.NO_OP);
    }

    private RebuildGraphProjection rebuild(List<EventRelationView> relationItems, List<MediatedCausalPath> pathItems) {
        var event = event(UUID.fromString("00000000-0000-0000-0000-000000000021"));
        var events = new EventGraphSnapshotExport() {
            @Override
            public EventGraphExportHandle open() {
                return new EventGraphExportHandle("events-1", "wm-events", Instant.EPOCH, Instant.MAX);
            }

            @Override
            public EventGraphSnapshotPage read(String exportId, String cursor, int pageSize) {
                return new EventGraphSnapshotPage(
                        exportId,
                        "wm-events",
                        cursor == null ? List.of(event) : List.of(),
                        "fp-events",
                        cursor == null ? "next" : null);
            }

            @Override
            public void close(String exportId) {}
        };
        var relations = new ActiveEventRelationExport() {
            @Override
            public ActiveEventRelationExportHandle open() {
                return new ActiveEventRelationExportHandle("relations-1", "wm-relations", Instant.EPOCH, Instant.MAX);
            }

            @Override
            public ActiveEventRelationPage read(String exportId, String cursor, int pageSize) {
                return new ActiveEventRelationPage(
                        exportId,
                        "wm-relations",
                        cursor == null ? relationItems : List.of(),
                        "fp-relations",
                        cursor == null ? "next" : null);
            }

            @Override
            public void close(String exportId) {}
        };
        var paths = new ActiveMediatedCausalPathExport() {
            @Override
            public ActiveMediatedCausalPathExportHandle open() {
                return new ActiveMediatedCausalPathExportHandle("paths-1", "wm-paths", Instant.EPOCH, Instant.MAX);
            }

            @Override
            public ActiveMediatedCausalPathPage read(String exportId, String cursor, int pageSize) {
                calls.add("read paths");
                return new ActiveMediatedCausalPathPage(
                        exportId,
                        "wm-paths",
                        cursor == null ? pathItems : List.of(),
                        "fp-paths",
                        cursor == null ? "next" : null);
            }

            @Override
            public void close(String exportId) {}
        };
        var replay = new ReplayProgress() {
            @Override
            public ReplayProgress.ReplayTarget capture() {
                return new ReplayProgress.ReplayTarget(Map.of());
            }

            @Override
            public long remaining(ReplayProgress.ReplayTarget target) {
                return 0;
            }
        };
        return new RebuildGraphProjection(
                events,
                relations,
                paths,
                store,
                new ProjectGraphChanges(store),
                rebuilds,
                replay,
                () -> Instant.EPOCH,
                ProjectionNotificationBarrier.NO_OP,
                List::of,
                List::of,
                HypothesisClaimQuotes.NONE);
    }

    private RebuildGraphProjection rebuild(
            List<EventRelationView> relationItems, ProjectionNotificationBarrier barrier) {
        return rebuild(relationItems, barrier, List::of, List::of);
    }

    private RebuildGraphProjection rebuild(
            List<EventRelationView> relationItems,
            ProjectionNotificationBarrier barrier,
            CausalModelReviewExport reviews,
            RelationHypothesisExport hypotheses) {
        var event = event(UUID.fromString("00000000-0000-0000-0000-000000000021"));
        var events = new EventGraphSnapshotExport() {
            @Override
            public EventGraphExportHandle open() {
                if (eventsOpenFailure != null) throw eventsOpenFailure;
                calls.add("open events");
                return new EventGraphExportHandle("events-1", "wm-events", Instant.EPOCH, Instant.MAX);
            }

            @Override
            public EventGraphSnapshotPage read(String exportId, String cursor, int pageSize) {
                calls.add("read events");
                return new EventGraphSnapshotPage(
                        exportId,
                        "wm-events",
                        cursor == null ? List.of(event) : List.of(),
                        "fp-events",
                        cursor == null ? "next" : null);
            }

            @Override
            public void close(String exportId) {
                calls.add("close events");
            }
        };
        var relations = new ActiveEventRelationExport() {
            @Override
            public ActiveEventRelationExportHandle open() {
                calls.add("open relations");
                return new ActiveEventRelationExportHandle("relations-1", "wm-relations", Instant.EPOCH, Instant.MAX);
            }

            @Override
            public ActiveEventRelationPage read(String exportId, String cursor, int pageSize) {
                calls.add("read relations");
                int start = cursor == null ? 0 : Integer.parseInt(cursor);
                int end = Math.min(start + pageSize, relationItems.size());
                String next = cursor == null || end < relationItems.size() ? Integer.toString(end) : null;
                return new ActiveEventRelationPage(
                        exportId, "wm-relations", relationItems.subList(start, end), "fp-relations", next);
            }

            @Override
            public void close(String exportId) {
                calls.add("close relations");
            }
        };
        var replay = new ReplayProgress() {
            @Override
            public ReplayProgress.ReplayTarget capture() {
                return new ReplayProgress.ReplayTarget(Map.of("event-graph-snapshot.changed.v1/0", 7L));
            }

            @Override
            public long remaining(ReplayProgress.ReplayTarget target) {
                return 0;
            }
        };
        return new RebuildGraphProjection(
                events,
                relations,
                store,
                new ProjectGraphChanges(store),
                rebuilds,
                replay,
                () -> Instant.EPOCH,
                barrier,
                reviews,
                hypotheses);
    }

    private static EventGraphSnapshot event(UUID id) {
        return new EventGraphSnapshot(
                new EventGraphSnapshot.EventNode(
                        id, "POLICY_CHANGE", "OCCURRED", Instant.EPOCH, null, "DAY", null, null, 1, 1),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                1,
                "b".repeat(64));
    }

    private static RelationHypothesisExport.Item hypothesis(UUID id) {
        return new RelationHypothesisExport.Item(
                id,
                UUID.randomUUID(),
                EVENT,
                UUID.randomUUID(),
                "SEARCH",
                true,
                1,
                "a".repeat(64),
                "UNDETERMINED",
                null,
                0,
                "DEFERRED",
                "DEFER",
                "POLICY",
                List.of(),
                null,
                null,
                Instant.EPOCH);
    }

    private static EventRelationView relation(String status) {
        return relation(status, "00000000-0000-0000-0000-000000000022");
    }

    private static EventRelationView relation(String status, String id) {
        return new EventRelationView(
                UUID.fromString(id),
                1,
                UUID.randomUUID(),
                UUID.fromString("00000000-0000-0000-0000-000000000021"),
                UUID.fromString("00000000-0000-0000-0000-000000000023"),
                "CAUSES",
                status,
                UUID.randomUUID(),
                1,
                UUID.randomUUID(),
                0.8,
                "POLICY_SUPPORT_SCORE",
                "s1",
                "d1",
                Instant.EPOCH,
                null,
                null);
    }

    private static MediatedCausalPath mediatedPath() {
        return MediatedCausalPath.capture(
                UUID.fromString("00000000-0000-0000-0000-000000000130"),
                1,
                UUID.fromString("00000000-0000-0000-0000-000000000021"),
                UUID.fromString("00000000-0000-0000-0000-000000000023"),
                MediatedCausalPath.Mediation.MEDIATED,
                MediatedCausalPath.Status.ACTIVE,
                List.of(
                        new MediatedCausalPath.Step(
                                1,
                                MediatedCausalPath.SOURCE,
                                "MIDDLE",
                                MediatedCausalPath.Proposition.capture(
                                        "CONTRIBUTES_TO", "POSITIVE", "OCCURRED", "source changes middle"),
                                List.of("e1"),
                                MediatedCausalPath.Basis.CASE_EVIDENCE),
                        new MediatedCausalPath.Step(
                                2,
                                "MIDDLE",
                                MediatedCausalPath.TARGET,
                                MediatedCausalPath.Proposition.capture(
                                        "CONTRIBUTES_TO", "POSITIVE", "OCCURRED", "middle changes target"),
                                List.of("e2"),
                                MediatedCausalPath.Basis.CASE_EVIDENCE)),
                Instant.EPOCH);
    }

    private static final class OrderedStore implements GraphProjectionStore {
        private final List<String> calls;
        OwnedCounts counts = new OwnedCounts(0, 0);
        RuntimeException relationFailure;
        RelationProjection projectedRelation;
        MediatedPathProjection projectedPath;
        final List<HypothesisProjection> projectedHypotheses = new ArrayList<>();
        long pathCount;
        String pathFingerprint;

        private OrderedStore(List<String> calls) {
            this.calls = calls;
        }

        @Override
        public void ensureSchema() {
            calls.add("schema");
        }

        @Override
        public ProjectionResult projectEvent(EventGraphSnapshot snapshot) {
            calls.add("event");
            return ProjectionResult.APPLIED;
        }

        @Override
        public ProjectionResult projectRelation(RelationProjection relation) {
            if (relationFailure != null) throw relationFailure;
            projectedRelation = relation;
            calls.add("relation");
            return ProjectionResult.APPLIED;
        }

        @Override
        public ProjectionResult removeRelation(UUID id, long version, String fingerprint) {
            return ProjectionResult.REMOVED;
        }

        @Override
        public ProjectionResult projectPath(MediatedPathProjection path) {
            projectedPath = path;
            calls.add("path");
            return ProjectionResult.APPLIED;
        }

        @Override
        public ProjectionResult removePath(UUID id, long version, String fingerprint) {
            return ProjectionResult.REMOVED;
        }

        @Override
        public ProjectionResult projectHypothesis(HypothesisProjection hypothesis) {
            projectedHypotheses.add(hypothesis);
            return ProjectionResult.APPLIED;
        }

        @Override
        public void clearOwnedSubgraph() {
            calls.add("clear");
        }

        @Override
        public OwnedCounts countOwned() {
            return counts;
        }

        OwnedFingerprints fingerprints;

        @Override
        public Optional<OwnedFingerprints> fingerprintOwned() {
            return Optional.ofNullable(fingerprints);
        }

        @Override
        public long countMediatedPaths() {
            return pathCount;
        }

        @Override
        public Optional<String> fingerprintMediatedPaths() {
            return Optional.ofNullable(pathFingerprint);
        }
    }

    private static final class RecordingRebuilds implements GraphRebuildStore {
        private final List<String> calls;
        boolean loseLeaseOnPage;

        private RecordingRebuilds(List<String> calls) {
            this.calls = calls;
        }

        @Override
        public UUID acquire(Instant now) {
            calls.add("acquire");
            return RUN;
        }

        @Override
        public void recordExports(UUID runId, Exports exports, Instant at) {
            calls.add("exports " + exports.eventsExportId() + "@" + exports.eventsWatermark() + " "
                    + exports.relationsExportId() + "@" + exports.relationsWatermark());
        }

        @Override
        public void recordPage(UUID runId, Phase phase, int pageNumber, int itemCount, String fingerprint, Instant at) {
            if (loseLeaseOnPage) throw new GraphRebuildLeaseException("lost");
            calls.add("page " + phase + " " + pageNumber + " " + itemCount + " " + fingerprint);
        }

        @Override
        public void startReplay(UUID runId, int events, int relations, ReplayProgress.ReplayTarget target, Instant at) {
            calls.add("replay " + events + "/" + relations + " to " + target.positions());
        }

        @Override
        public Optional<Replaying> replaying() {
            return Optional.empty();
        }

        @Override
        public boolean markReady(UUID runId, Instant at) {
            return true;
        }

        @Override
        public void fail(UUID runId, String errorCode, Instant at) {
            calls.add("fail " + errorCode);
        }
    }
}
