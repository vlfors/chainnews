package dev.vlfors.chainnews.graph.internal.application.rebuild;

import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotExport;
import dev.vlfors.chainnews.graph.internal.application.port.GraphClock;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;
import dev.vlfors.chainnews.graph.internal.application.port.GraphRebuildStore;
import dev.vlfors.chainnews.graph.internal.application.port.HypothesisClaimQuotes;
import dev.vlfors.chainnews.graph.internal.application.port.GraphRebuildStore.Phase;
import dev.vlfors.chainnews.graph.internal.application.port.ReplayProgress;
import dev.vlfors.chainnews.graph.internal.application.port.ProjectionNotificationBarrier;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionContractException;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionNotReadyException;
import dev.vlfors.chainnews.graph.internal.application.projection.HypothesisSnapshots;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectGraphChanges;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectionFingerprint;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationExport;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveMediatedCausalPathExport;
import dev.vlfors.chainnews.causality.modelreviews.CausalModelReviewExport;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.hypotheses.RelationHypothesisExport;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Controlled full rebuild from PostgreSQL public exports only. Online projection is paused while the
 * lease marks readiness REBUILDING (messages wait in Kafka). After the exports are projected the run
 * turns REPLAYING: online projection resumes and {@link FinishGraphReplay} turns it READY once the
 * queued messages are consumed. A failed run leaves readiness FAILED; a retry starts from scratch.
 *
 * <p>The relation export is opened before the Event export. Events are never deleted, so every
 * endpoint of a relation active in the earlier snapshot is present in the later one, and a missing
 * endpoint is a genuine contract violation rather than a race between the two exports.
 */
public final class RebuildGraphProjection {
    private final EventGraphSnapshotExport events;
    private final ActiveEventRelationExport relations;
    private final ActiveMediatedCausalPathExport paths;
    private final GraphProjectionStore store;
    private final ProjectGraphChanges projector;
    private final GraphRebuildStore rebuilds;
    private final ReplayProgress replay;
    private final GraphClock clock;
    private final ProjectionNotificationBarrier notificationBarrier;
    private final CausalModelReviewExport reviews;
    private final RelationHypothesisExport hypotheses;
    private final HypothesisClaimQuotes claimQuotes;

    public RebuildGraphProjection(
            EventGraphSnapshotExport events,
            ActiveEventRelationExport relations,
            GraphProjectionStore store,
            ProjectGraphChanges projector,
            GraphRebuildStore rebuilds,
            ReplayProgress replay,
            GraphClock clock) {
        this(
                events,
                relations,
                store,
                projector,
                rebuilds,
                replay,
                clock,
                ProjectionNotificationBarrier.NO_OP,
                List::of,
                List::of);
    }

    public RebuildGraphProjection(
            EventGraphSnapshotExport events,
            ActiveEventRelationExport relations,
            GraphProjectionStore store,
            ProjectGraphChanges projector,
            GraphRebuildStore rebuilds,
            ReplayProgress replay,
            GraphClock clock,
            ProjectionNotificationBarrier notificationBarrier) {
        this(events, relations, store, projector, rebuilds, replay, clock, notificationBarrier, List::of, List::of);
    }

    public RebuildGraphProjection(
            EventGraphSnapshotExport events,
            ActiveEventRelationExport relations,
            GraphProjectionStore store,
            ProjectGraphChanges projector,
            GraphRebuildStore rebuilds,
            ReplayProgress replay,
            GraphClock clock,
            ProjectionNotificationBarrier notificationBarrier,
            CausalModelReviewExport reviews) {
        this(events, relations, store, projector, rebuilds, replay, clock, notificationBarrier, reviews, List::of);
    }

    public RebuildGraphProjection(
            EventGraphSnapshotExport events,
            ActiveEventRelationExport relations,
            GraphProjectionStore store,
            ProjectGraphChanges projector,
            GraphRebuildStore rebuilds,
            ReplayProgress replay,
            GraphClock clock,
            ProjectionNotificationBarrier notificationBarrier,
            CausalModelReviewExport reviews,
            RelationHypothesisExport hypotheses) {
        this(
                events,
                relations,
                store,
                projector,
                rebuilds,
                replay,
                clock,
                notificationBarrier,
                reviews,
                hypotheses,
                HypothesisClaimQuotes.NONE);
    }

    public RebuildGraphProjection(
            EventGraphSnapshotExport events,
            ActiveEventRelationExport relations,
            GraphProjectionStore store,
            ProjectGraphChanges projector,
            GraphRebuildStore rebuilds,
            ReplayProgress replay,
            GraphClock clock,
            ProjectionNotificationBarrier notificationBarrier,
            CausalModelReviewExport reviews,
            RelationHypothesisExport hypotheses,
            HypothesisClaimQuotes claimQuotes) {
        this(
                events,
                relations,
                ActiveMediatedCausalPathExport.EMPTY,
                store,
                projector,
                rebuilds,
                replay,
                clock,
                notificationBarrier,
                reviews,
                hypotheses,
                claimQuotes);
    }

    public RebuildGraphProjection(
            EventGraphSnapshotExport events,
            ActiveEventRelationExport relations,
            ActiveMediatedCausalPathExport paths,
            GraphProjectionStore store,
            ProjectGraphChanges projector,
            GraphRebuildStore rebuilds,
            ReplayProgress replay,
            GraphClock clock,
            ProjectionNotificationBarrier notificationBarrier,
            CausalModelReviewExport reviews,
            RelationHypothesisExport hypotheses,
            HypothesisClaimQuotes claimQuotes) {
        this.claimQuotes = claimQuotes;
        this.events = events;
        this.relations = relations;
        this.paths = paths;
        this.store = store;
        this.projector = projector;
        this.rebuilds = rebuilds;
        this.replay = replay;
        this.clock = clock;
        this.notificationBarrier = notificationBarrier;
        this.reviews = reviews;
        this.hypotheses = hypotheses;
    }

    public Result rebuild(int pageSize) {
        var startedAt = clock.now();
        var runId = rebuilds.acquire(startedAt);
        String relationExport = null;
        String pathExport = null;
        String eventExport = null;
        try {
            var relationHandle = relations.open();
            relationExport = relationHandle.exportId();
            var pathHandle = paths.open();
            pathExport = pathHandle.exportId();
            var eventHandle = events.open();
            eventExport = eventHandle.exportId();
            rebuilds.recordExports(
                    runId,
                    new GraphRebuildStore.Exports(
                            eventHandle.exportId(),
                            eventHandle.watermark(),
                            relationHandle.exportId(),
                            relationHandle.watermark(),
                            pathHandle.exportId(),
                            pathHandle.watermark()),
                    clock.now());
            store.clearOwnedSubgraph();
            store.ensureSchema();
            var eventAudit = projectEvents(runId, eventExport, pageSize);
            var relationAudit = projectRelations(runId, relationExport, pageSize);
            var pathAudit = projectPaths(runId, pathExport, pageSize);
            var hypothesisCount = projectHypotheses(pageSize);
            int eventCount = eventAudit.count();
            int relationCount = relationAudit.count();
            verify(eventAudit, relationAudit, pathAudit, hypothesisCount);
            // Do not capture Kafka positions while graph notifications are still only in PostgreSQL.
            notificationBarrier.awaitPublished(startedAt, clock.now());
            rebuilds.startReplay(runId, eventCount, relationCount, replay.capture(), clock.now());
            return new Result(runId, eventCount, relationCount);
        } catch (RuntimeException failure) {
            rebuilds.fail(runId, errorCode(failure), clock.now());
            throw failure;
        } finally {
            if (eventExport != null) events.close(eventExport);
            if (pathExport != null) paths.close(pathExport);
            if (relationExport != null) relations.close(relationExport);
        }
    }

    private int projectHypotheses(int pageSize) {
        try (var hypothesisExport = new OpenExport(hypotheses.open().exportId(), hypotheses::close);
                var reviewExport = new OpenExport(reviews.open().exportId(), reviews::close)) {
            int hypothesisCount = 0;
            String cursor = null;
            do {
                var page = hypotheses.read(hypothesisExport.id(), cursor, pageSize);
                var reviewsByHypothesis = reviews.findInSnapshot(
                        reviewExport.id(),
                        page.items().stream()
                                .map(RelationHypothesisExport.Item::hypothesisId)
                                .toList());
                var quotes = claimQuotes.find(
                        page.items().stream().map(RebuildGraphProjection::pair).toList());
                for (var hypothesis : page.items()) {
                    projector.hypothesis(HypothesisSnapshots.assemble(
                            hypothesis,
                            reviewsByHypothesis.get(hypothesis.hypothesisId()),
                            quotes.getOrDefault(pair(hypothesis), List.of())));
                }
                hypothesisCount += page.items().size();
                cursor = page.nextCursor();
            } while (cursor != null);
            return hypothesisCount;
        }
    }

    private static HypothesisClaimQuotes.Pair pair(RelationHypothesisExport.Item hypothesis) {
        return new HypothesisClaimQuotes.Pair(hypothesis.sourceEventId(), hypothesis.targetEventId());
    }

    private Audit projectEvents(UUID runId, String exportId, int pageSize) {
        int count = 0, pageNumber = 0;
        var fingerprint = new ProjectionFingerprint();
        String cursor = null;
        do {
            var page = events.read(exportId, cursor, pageSize);
            var lines = new ArrayList<String>(page.items().size());
            page.items().forEach(item -> {
                projector.event(item);
                lines.add(item.event().eventId() + ":" + item.snapshotFingerprint());
            });
            fingerprint.appendPage(lines);
            rebuilds.recordPage(
                    runId, Phase.EVENTS, pageNumber++, page.items().size(), page.pageFingerprint(), clock.now());
            count += page.items().size();
            cursor = page.nextCursor();
        } while (cursor != null);
        return new Audit(count, fingerprint.finish());
    }

    /** Runs after every Event page, so a missing endpoint is a dangling relation and fails the run. */
    private Audit projectRelations(UUID runId, String exportId, int pageSize) {
        int count = 0, pageNumber = 0;
        var fingerprint = new ProjectionFingerprint();
        String cursor = null;
        do {
            var page = relations.read(exportId, cursor, pageSize);
            var lines = new ArrayList<String>(page.items().size());
            page.items().forEach(view -> {
                if (!"ACTIVE".equals(view.status())) {
                    throw new GraphProjectionContractException("active relation export returned " + view.status());
                }
                projector.relation(view);
                lines.add(view.relationId() + ":" + ProjectGraphChanges.fingerprint(view));
            });
            fingerprint.appendPage(lines);
            rebuilds.recordPage(
                    runId, Phase.RELATIONS, pageNumber++, page.items().size(), page.pageFingerprint(), clock.now());
            count += page.items().size();
            cursor = page.nextCursor();
        } while (cursor != null);
        return new Audit(count, fingerprint.finish());
    }

    private Audit projectPaths(UUID runId, String exportId, int pageSize) {
        int count = 0, pageNumber = 0;
        var fingerprint = new ProjectionFingerprint();
        String cursor = null;
        do {
            var page = paths.read(exportId, cursor, pageSize);
            var lines = new ArrayList<String>(page.items().size());
            page.items().forEach(path -> {
                if (path.status() != MediatedCausalPath.Status.ACTIVE) {
                    throw new GraphProjectionContractException("active path export returned " + path.status());
                }
                projector.path(path);
                lines.add(path.pathId() + ":" + path.materialFingerprint());
            });
            fingerprint.appendPage(lines);
            rebuilds.recordPage(
                    runId, Phase.PATHS, pageNumber++, page.items().size(), page.pageFingerprint(), clock.now());
            count += page.items().size();
            cursor = page.nextCursor();
        } while (cursor != null);
        return new Audit(count, fingerprint.finish());
    }

    private void verify(Audit eventAudit, Audit relationAudit, Audit pathAudit, int hypothesisCount) {
        var counts = store.countOwned();
        if (counts.events() != eventAudit.count()
                || counts.causalRelations() != relationAudit.count()
                || store.countMediatedPaths() != pathAudit.count()
                || counts.hypotheses() != hypothesisCount) {
            throw new GraphRebuildInvariantException(
                    "rebuilt graph has %d events/%d relations/%d paths/%d hypotheses, exports delivered %d/%d/%d/%d"
                            .formatted(
                                    counts.events(),
                                    counts.causalRelations(),
                                    store.countMediatedPaths(),
                                    counts.hypotheses(),
                                    eventAudit.count(),
                                    relationAudit.count(),
                                    pathAudit.count(),
                                    hypothesisCount));
        }
        store.fingerprintOwned().ifPresent(actual -> {
            if (!actual.events().equals(eventAudit.fingerprint())
                    || !actual.causalRelations().equals(relationAudit.fingerprint())) {
                throw new GraphRebuildInvariantException("rebuilt graph fingerprint differs from PostgreSQL exports");
            }
        });
        store.fingerprintMediatedPaths().ifPresent(actual -> {
            if (!actual.equals(pathAudit.fingerprint())) {
                throw new GraphRebuildInvariantException("rebuilt path fingerprint differs from PostgreSQL export");
            }
        });
    }

    private static String errorCode(RuntimeException failure) {
        return switch (failure) {
            case GraphRebuildLeaseException ignored -> "LEASE_LOST";
            case GraphRebuildInvariantException ignored -> "COUNT_MISMATCH";
            case GraphProjectionContractException ignored -> "CONTRACT";
            case GraphProjectionNotReadyException ignored -> "OUTBOX_NOT_PUBLISHED";
            default -> "REBUILD_FAILED";
        };
    }

    public record Result(UUID runId, int events, int relations) {}

    private record Audit(int count, String fingerprint) {}

    private record OpenExport(String id, Consumer<String> release) implements AutoCloseable {
        @Override
        public void close() {
            release.accept(id);
        }
    }
}
