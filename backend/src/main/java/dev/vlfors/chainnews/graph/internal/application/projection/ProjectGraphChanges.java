package dev.vlfors.chainnews.graph.internal.application.projection;

import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;
import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationView;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;

/** Framework-free projection use cases and allow-list mapping. */
public final class ProjectGraphChanges {
    private static final Set<String> ALLOWED_TYPES = Set.of("CAUSES", "CONTRIBUTES_TO");
    private final GraphProjectionStore store;

    public ProjectGraphChanges(GraphProjectionStore store) {
        this.store = store;
    }

    public ProjectionResult event(EventGraphSnapshot snapshot) {
        return store.projectEvent(snapshot);
    }

    public ProjectionResult retireEvent(UUID eventId, long version, String fingerprint) {
        return store.retireEvent(eventId, version, fingerprint);
    }

    public ProjectionResult hypothesis(GraphProjectionStore.HypothesisProjection hypothesis) {
        return store.projectHypothesis(hypothesis);
    }

    public ProjectionResult relation(EventRelationView view) {
        if (!ALLOWED_TYPES.contains(view.relationType())) {
            throw new GraphProjectionContractException("unsupported relation type: " + view.relationType());
        }
        var fingerprint = fingerprint(view);
        var relation = new RelationProjection(
                view.relationId(),
                view.relationVersion(),
                view.sourceEventId(),
                view.targetEventId(),
                view.relationType(),
                view.status(),
                view.decisionId(),
                view.decisionVersion(),
                view.supportScore(),
                view.scoreKind(),
                view.decisionPolicyVersion(),
                view.validFrom(),
                fingerprint,
                view.evidenceLevel(),
                view.finalVerdictVersion(),
                view.mediation());
        return relation.active()
                ? store.projectRelation(relation)
                : store.removeRelation(relation.relationId(), relation.relationVersion(), fingerprint);
    }

    public ProjectionResult path(MediatedCausalPath path) {
        var steps = path.steps().stream()
                .map(step -> new MediatedPathProjection.Step(
                        step.position(),
                        step.causeRef(),
                        step.effectRef(),
                        step.proposition().operator(),
                        step.proposition().polarity(),
                        step.proposition().modality(),
                        step.proposition().content(),
                        step.proposition().materialFingerprint(),
                        step.evidenceIds(),
                        step.basis().name()))
                .toList();
        var projection = new MediatedPathProjection(
                path.pathId(),
                path.pathVersion(),
                path.sourceEventId(),
                path.targetEventId(),
                path.mediation().name(),
                path.status().name(),
                path.endToEndRelationId(),
                path.endToEndRelationVersion(),
                path.materialFingerprint(),
                steps,
                path.recordedAt());
        return projection.active()
                ? store.projectPath(projection)
                : store.removePath(projection.pathId(), projection.pathVersion(), projection.fingerprint());
    }

    /**
     * Stable per relation version. Status is excluded: the reader reports an earlier ACTIVE version as
     * SUPERSEDED once a later version exists, so it is derived and changes over time.
     */
    public static String fingerprint(EventRelationView view) {
        return sha256(String.join(
                        "|",
                        view.relationId().toString(),
                        Long.toString(view.relationVersion()),
                        view.sourceEventId().toString(),
                        view.targetEventId().toString(),
                        view.relationType(),
                        view.decisionId().toString(),
                        Long.toString(view.decisionVersion()),
                        Double.toString(view.supportScore()),
                        view.scoreKind(),
                        view.decisionPolicyVersion(),
                        view.validFrom().toString())
                + (view.evidenceLevel() == null
                        ? ""
                        : "|evidence=" + view.evidenceLevel() + "|verdict=" + view.finalVerdictVersion())
                + "|mediation=" + view.mediation());
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
