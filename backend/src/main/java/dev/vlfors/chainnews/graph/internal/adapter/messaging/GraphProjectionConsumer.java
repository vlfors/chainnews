package dev.vlfors.chainnews.graph.internal.adapter.messaging;

import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotChanged;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotReader;
import dev.vlfors.chainnews.graph.internal.adapter.observability.GraphProjectionTelemetry;
import dev.vlfors.chainnews.graph.internal.application.port.GraphClock;
import dev.vlfors.chainnews.graph.internal.application.port.HypothesisClaimQuotes;
import dev.vlfors.chainnews.graph.internal.application.port.ProjectionInboxStore;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphEndpointMissingException;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionContractException;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionNotReadyException;
import dev.vlfors.chainnews.causality.modelreviews.CausalModelReviewExport;
import dev.vlfors.chainnews.graph.internal.application.projection.HypothesisSnapshots;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectGraphChanges;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectionResult;
import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationReader;
import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationView;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPathReader;
import dev.vlfors.chainnews.validation.hypotheses.RelationHypothesisExport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Notification-only workers: hypothesis detail is the current PostgreSQL snapshot, not the Kafka payload. */
@Component
@ConditionalOnProperty(prefix = "chainnews.graph", name = "enabled", havingValue = "true", matchIfMissing = true)
class GraphProjectionConsumer {
    static final String GROUP = "${chainnews.graph.messaging.consumer-name:chainnews-graph-v1}";

    private final EventGraphSnapshotReader events;
    private final EventRelationReader relations;
    private final MediatedCausalPathReader paths;
    private final RelationHypothesisExport hypotheses;
    private final CausalModelReviewExport reviews;
    private final ProjectGraphChanges projector;
    private final ProjectionInboxStore inbox;
    private final GraphClock clock;
    private final ObjectMapper mapper;
    private final ObjectReader reviewReader;
    private final ObjectReader decisionReader;
    private final GraphProjectionTelemetry telemetry;
    private final HypothesisClaimQuotes claimQuotes;

    GraphProjectionConsumer(
            EventGraphSnapshotReader events,
            EventRelationReader relations,
            MediatedCausalPathReader paths,
            RelationHypothesisExport hypotheses,
            CausalModelReviewExport reviews,
            ProjectGraphChanges projector,
            ProjectionInboxStore inbox,
            GraphClock clock,
            ObjectMapper mapper,
            GraphProjectionTelemetry telemetry,
            HypothesisClaimQuotes claimQuotes) {
        this.claimQuotes = claimQuotes;
        this.events = events;
        this.relations = relations;
        this.paths = paths;
        this.hypotheses = hypotheses;
        this.reviews = reviews;
        this.projector = projector;
        this.inbox = inbox;
        this.clock = clock;
        this.mapper = mapper;
        this.reviewReader = mapper.readerFor(ModelReviewGraphMessage.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        this.decisionReader = mapper.readerFor(CausalDecisionGraphMessage.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        this.telemetry = telemetry;
    }

    @KafkaListener(
            topics = "#{@graphProjectionTopics.subscription('events')}",
            groupId = GROUP,
            containerFactory = "graphKafkaListenerContainerFactory")
    void eventChanged(String payload) {
        observed("EVENT", () -> projectEvent(payload));
    }

    @KafkaListener(
            topics = "#{@graphProjectionTopics.subscription('relations')}",
            groupId = GROUP,
            containerFactory = "graphKafkaListenerContainerFactory")
    void relationChanged(String payload) {
        observed("RELATION", () -> projectRelation(payload));
    }

    @KafkaListener(
            topics = "#{@graphProjectionTopics.subscription('paths')}",
            groupId = GROUP,
            containerFactory = "graphKafkaListenerContainerFactory")
    void mediatedPathChanged(String payload) {
        observed("MEDIATED_PATH", () -> projectPath(payload));
    }

    @KafkaListener(
            topics = "#{@graphProjectionTopics.subscription('reviews')}",
            groupId = GROUP,
            containerFactory = "graphKafkaListenerContainerFactory")
    void modelReviewCompleted(String payload) {
        observed("HYPOTHESIS", () -> projectHypothesis(payload));
    }

    @KafkaListener(
            topics = "#{@graphProjectionTopics.subscription('pendingSol')}",
            groupId = GROUP,
            containerFactory = "graphKafkaListenerContainerFactory")
    void modelReviewPendingSol(String payload) {
        observed("HYPOTHESIS", () -> projectHypothesis(payload));
    }

    @KafkaListener(
            topics = "#{@graphProjectionTopics.subscription('decisions')}",
            groupId = GROUP,
            containerFactory = "graphKafkaListenerContainerFactory")
    void decisionCompleted(String payload) {
        observed("HYPOTHESIS", () -> projectPolicyHypothesis(payload));
    }

    private String projectHypothesis(String payload) {
        ModelReviewGraphMessage message = reviewReader.readValue(payload);
        if (message.messageId() == null
                || message.schemaVersion() == null
                || message.schemaVersion() != 1
                || message.reviewId() == null
                || message.hypothesisId() == null) {
            throw new GraphProjectionContractException("invalid model review graph envelope");
        }
        var fingerprint = ProjectGraphChanges.sha256(message.reviewId() + "|" + message.hypothesisId());
        return project(
                message.messageId(),
                "HYPOTHESIS",
                message.reviewId(),
                1,
                fingerprint,
                () -> projectSnapshot(message.hypothesisId(), true));
    }

    private String projectPolicyHypothesis(String payload) {
        CausalDecisionGraphMessage message = decisionReader.readValue(payload);
        if (message.messageId() == null
                || !Integer.valueOf(1).equals(message.schemaVersion())
                || message.decisionId() == null
                || message.decisionVersion() == null
                || message.decisionVersion() <= 0
                || message.hypothesisId() == null) {
            throw new GraphProjectionContractException("invalid causal decision graph envelope");
        }
        var fingerprint = ProjectGraphChanges.sha256(
                message.decisionId() + "|" + message.decisionVersion() + "|" + message.hypothesisId());
        return project(
                message.messageId(),
                "HYPOTHESIS",
                message.decisionId(),
                message.decisionVersion(),
                fingerprint,
                () -> projectSnapshot(message.hypothesisId(), false));
    }

    /** A review notification is retryable until that review is visible. A decision may still have no review. */
    private String projectSnapshot(UUID hypothesisId, boolean reviewRequired) {
        var hypothesis = hypotheses
                .find(hypothesisId)
                .orElseThrow(() -> new IllegalStateException("hypothesis detail is not visible yet"));
        var review = reviews.find(hypothesisId);
        if (reviewRequired && review.isEmpty()) {
            throw new IllegalStateException("model review detail is not visible yet");
        }
        var pair = new HypothesisClaimQuotes.Pair(hypothesis.sourceEventId(), hypothesis.targetEventId());
        var quotes = claimQuotes.find(List.of(pair)).getOrDefault(pair, List.of());
        return projector
                .hypothesis(HypothesisSnapshots.assemble(hypothesis, review.orElse(null), quotes))
                .name();
    }

    private String projectEvent(String payload) {
        var message = mapper.readValue(payload, EventGraphSnapshotChanged.class);
        if (message.messageId() == null
                || message.schemaVersion() != 1
                || message.eventId() == null
                || message.snapshotVersion() <= 0
                || message.snapshotFingerprint() == null) {
            throw new GraphProjectionContractException("invalid Event graph envelope");
        }
        if (message.changeKind() == EventGraphSnapshotChanged.ChangeKind.RETIRE) {
            return project(
                    message.messageId(),
                    "EVENT",
                    message.eventId(),
                    message.snapshotVersion(),
                    message.snapshotFingerprint(),
                    () -> projector
                            .retireEvent(message.eventId(), message.snapshotVersion(), message.snapshotFingerprint())
                            .name());
        }
        EventGraphSnapshot snapshot = events.findVersion(message.eventId(), message.snapshotVersion())
                .orElseThrow(() -> new IllegalStateException("Event graph detail is not visible yet"));
        if (!snapshot.snapshotFingerprint().equals(message.snapshotFingerprint())) {
            throw new GraphProjectionContractException("Event graph header/detail fingerprint mismatch");
        }
        return project(
                message.messageId(),
                "EVENT",
                message.eventId(),
                snapshot.snapshotVersion(),
                snapshot.snapshotFingerprint(),
                () -> projector.event(snapshot).name());
    }

    private String projectRelation(String payload) {
        var message = mapper.readValue(payload, RelationLifecycleMessage.class);
        if (message.messageId() == null
                || !Integer.valueOf(1).equals(message.schemaVersion())
                || message.relationId() == null
                || message.relationVersion() == null
                || message.relationVersion() <= 0) {
            throw new GraphProjectionContractException("invalid relation graph envelope");
        }
        var detail = relations
                .findVersion(message.relationId(), message.relationVersion())
                .orElseThrow(() -> new IllegalStateException("relation detail is not visible yet"));
        if (!detail.sourceEventId().equals(message.sourceEventId())
                || !detail.targetEventId().equals(message.targetEventId())
                || !detail.relationType().equals(message.relationType())) {
            throw new GraphProjectionContractException("relation graph header/detail mismatch");
        }
        var fingerprint = ProjectGraphChanges.fingerprint(detail);
        return project(
                message.messageId(),
                "RELATION",
                message.relationId(),
                message.relationVersion(),
                fingerprint,
                () -> projectWithEndpoints(detail).name());
    }

    private String projectPath(String payload) {
        var message = mapper.readValue(payload, MediatedPathLifecycleMessage.class);
        if (message.messageId() == null
                || !Integer.valueOf(1).equals(message.schemaVersion())
                || message.pathId() == null
                || message.pathVersion() == null
                || message.pathVersion() <= 0
                || message.sourceEventId() == null
                || message.targetEventId() == null
                || message.materialFingerprint() == null) {
            throw new GraphProjectionContractException("invalid mediated path graph envelope");
        }
        var detail = paths.findVersion(message.pathId(), message.pathVersion())
                .orElseThrow(() -> new IllegalStateException("mediated path detail is not visible yet"));
        if (!detail.sourceEventId().equals(message.sourceEventId())
                || !detail.targetEventId().equals(message.targetEventId())
                || !detail.mediation().name().equals(message.mediation())
                || !detail.status().name().equals(message.status())
                || !detail.materialFingerprint().equals(message.materialFingerprint())) {
            throw new GraphProjectionContractException("mediated path graph header/detail mismatch");
        }
        return project(
                message.messageId(),
                "MEDIATED_PATH",
                message.pathId(),
                message.pathVersion(),
                message.materialFingerprint(),
                () -> projectPathWithEndpoints(detail).name());
    }

    /**
     * A relation may overtake its Event notifications (separate topics). Missing endpoints are then
     * projected from the current authoritative snapshot and the relation is retried once; an Event not
     * visible in PostgreSQL yet keeps the message retryable.
     */
    private ProjectionResult projectWithEndpoints(EventRelationView detail) {
        try {
            return projector.relation(detail);
        } catch (GraphEndpointMissingException missing) {
            for (var endpoint : List.of(detail.sourceEventId(), detail.targetEventId())) {
                events.findLatest(endpoint).ifPresent(projector::event);
            }
            return projector.relation(detail);
        }
    }

    private ProjectionResult projectPathWithEndpoints(MediatedCausalPath detail) {
        try {
            return projector.path(detail);
        } catch (GraphEndpointMissingException missing) {
            for (var endpoint : List.of(detail.sourceEventId(), detail.targetEventId())) {
                events.findLatest(endpoint).ifPresent(projector::event);
            }
            return projector.path(detail);
        }
    }

    /** Records outcome and latency of one delivery; labels are bounded codes only. */
    private void observed(String type, Supplier<String> delivery) {
        var started = System.nanoTime();
        var outcome = "TRANSIENT";
        try {
            outcome = delivery.get();
        } catch (GraphProjectionNotReadyException exception) {
            outcome = "NOT_READY";
            throw exception;
        } catch (GraphProjectionContractException | IllegalArgumentException | JacksonException exception) {
            outcome = "CONTRACT";
            throw exception;
        } catch (GraphEndpointMissingException exception) {
            outcome = "MISSING_ENDPOINT";
            throw exception;
        } finally {
            telemetry.message(type, outcome, Duration.ofNanos(System.nanoTime() - started));
        }
    }

    private String project(
            UUID messageId, String type, UUID id, long version, String fingerprint, Supplier<String> mutation) {
        var now = clock.now();
        var receipt = inbox.receive(messageId, type, id, version, fingerprint, now);
        if (receipt == ProjectionInboxStore.Receipt.COMPLETED) return "ALREADY_COMPLETED";
        if (receipt == ProjectionInboxStore.Receipt.REJECTED) {
            throw new GraphProjectionContractException("projection envelope conflicts with aggregate fence");
        }
        try {
            var outcome = mutation.get();
            inbox.complete(messageId, outcome, clock.now());
            return outcome;
        } catch (GraphProjectionContractException exception) {
            inbox.fail(messageId, "CONTRACT", false, clock.now());
            throw exception;
        } catch (RuntimeException exception) {
            inbox.fail(messageId, "TRANSIENT", true, clock.now());
            throw exception;
        }
    }
}
