package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathRequest;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalPathWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.MechanismPathNominator;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/** Adapts the existing bounded bridge retrieval; it adds no causal authority. */
public final class AnalysisStoreMechanismPathNominator implements MechanismPathNominator {
    private final CausalAnalysisStore analyses;
    private final String reviewContractFingerprint;

    public AnalysisStoreMechanismPathNominator(CausalAnalysisStore analyses, String reviewContractFingerprint) {
        this.analyses = analyses;
        if (reviewContractFingerprint == null || !reviewContractFingerprint.matches("^[0-9a-f]{64}$")) {
            throw new IllegalArgumentException("review contract fingerprint must be a SHA-256 value");
        }
        this.reviewContractFingerprint = reviewContractFingerprint;
    }

    @Override
    public List<CausalPathWorkStore.PathAlternative> nominate(CausalPathRequest request) {
        var source = new EventVersionKey(
                request.source().eventId(),
                request.source().factsVersion(),
                request.source().membershipVersion());
        var target = new EventVersionKey(
                request.target().eventId(),
                request.target().factsVersion(),
                request.target().membershipVersion());
        var bridges = analyses.findMechanismBridges(List.of(new CausalAnalysisStore.MechanismRequest(source, target)));
        var result = new ArrayList<CausalPathWorkStore.PathAlternative>();
        for (var bridge : bridges) {
            var keys = new ArrayList<EventVersionKey>();
            keys.add(source);
            keys.addAll(bridge.intermediates());
            keys.add(target);
            var distinct = new LinkedHashSet<>(
                    keys.stream().map(EventVersionKey::eventId).toList());
            if (distinct.size() != keys.size()) continue;
            var legs = new ArrayList<CausalPathWorkStore.Leg>();
            for (int index = 0; index < keys.size() - 1; index++) {
                var cause = keys.get(index);
                var effect = keys.get(index + 1);
                var candidate = bridge.candidateIds().get(index);
                var material = legFingerprint(cause, effect, candidate, reviewContractFingerprint);
                legs.add(
                        new CausalPathWorkStore.Leg(index + 1, cause.eventId(), effect.eventId(), candidate, material));
            }
            var pathMaterial = CausalFingerprint.sha256("mechanism-path-plan-v1|" + request.materialFingerprint() + "|"
                    + keys + "|" + bridge.candidateIds());
            result.add(new CausalPathWorkStore.PathAlternative(
                    bridge.retrievalRank(),
                    keys.stream().map(EventVersionKey::eventId).toList(),
                    legs,
                    pathMaterial));
        }
        return List.copyOf(result);
    }

    static String legFingerprint(
            EventVersionKey cause, EventVersionKey effect, UUID candidate, String reviewContractFingerprint) {
        return CausalFingerprint.sha256(
                "mechanism-leg-v2|" + cause + "|" + effect + "|" + candidate + "|" + reviewContractFingerprint);
    }
}
