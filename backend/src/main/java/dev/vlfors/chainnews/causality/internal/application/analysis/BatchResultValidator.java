package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.GroupResult;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Semantic validation of a schema-valid response. Unknown groups and candidates placed in a
 * foreign group reject the envelope (no results): the model may not add or move pairs. Missing
 * or duplicated coverage of an expected group/candidate is a semantic failure of only those
 * pairs and goes to partial re-drive. Optional group ranking/competition/joint-influence output
 * is validated separately and is discarded when invalid; it must not erase otherwise valid pair
 * assessments. Inside a valid envelope each pair is validated on its own: evidence must belong
 * to the pair's source or the group's target, so groups cannot be mixed.
 */
public final class BatchResultValidator {
    private final AnalysisSettings settings;

    public BatchResultValidator(AnalysisSettings settings) {
        this.settings = settings;
    }

    public record Report(
            List<String> envelopeErrors,
            Map<String, GroupValidation> groups,
            List<AnalysisBatchOutput.CrossGroupObservation> observations) {
        public boolean envelopeValid() {
            return envelopeErrors.isEmpty();
        }
    }

    /** Per chunk: valid canonical assessments, invalid/missing candidates with safe codes, group result. */
    public record GroupValidation(
            Map<UUID, CausalAssessment> valid,
            Map<UUID, List<String>> invalid,
            GroupResult groupResult,
            List<String> groupErrors) {}

    public Report validate(PreparedBatch batch, AnalysisBatchOutput output) {
        var input = batch.input();
        var groupsByRef = new LinkedHashMap<String, AnalysisBatchInput.InputGroup>();
        input.groups().forEach(group -> groupsByRef.put(group.ref(), group));
        var envelope = new ArrayList<String>();
        var seenGroups = new HashSet<String>();
        var duplicatedGroups = new HashSet<String>();
        for (var group : output.groups()) {
            var expected = groupsByRef.get(group.groupRef());
            if (expected == null) {
                envelope.add("UNKNOWN_GROUP");
                continue;
            }
            if (!seenGroups.add(group.groupRef())) duplicatedGroups.add(group.groupRef());
            var own = expected.pairs().stream()
                    .map(AnalysisBatchInput.InputPair::ref)
                    .toList();
            for (var pair : group.pairs()) {
                if (!own.contains(pair.candidateRef())) envelope.add("CANDIDATE_OUTSIDE_GROUP");
            }
        }
        if (!envelope.isEmpty()) {
            return new Report(envelope.stream().distinct().sorted().toList(), Map.of(), List.of());
        }

        var evidence = new HashMap<String, AnalysisBatchInput.CatalogEvidence>();
        input.evidence().forEach(item -> evidence.put(item.ref(), item));
        var outputByRef = new HashMap<String, AnalysisBatchOutput.OutputGroup>();
        output.groups().forEach(group -> outputByRef.put(group.groupRef(), group));
        var groups = new LinkedHashMap<String, GroupValidation>();
        for (var expected : input.groups()) {
            var chunkKey = resolve(batch, expected.ref());
            var produced = outputByRef.get(expected.ref());
            groups.put(
                    chunkKey,
                    validateGroup(
                            batch,
                            expected,
                            duplicatedGroups.contains(expected.ref()) ? null : produced,
                            duplicatedGroups.contains(expected.ref()),
                            evidence));
        }
        return new Report(List.of(), groups, observations(batch, output, groupsByRef));
    }

    private GroupValidation validateGroup(
            PreparedBatch batch,
            AnalysisBatchInput.InputGroup expected,
            AnalysisBatchOutput.OutputGroup produced,
            boolean duplicatedGroup,
            Map<String, AnalysisBatchInput.CatalogEvidence> evidence) {
        var valid = new LinkedHashMap<UUID, CausalAssessment>();
        var invalid = new LinkedHashMap<UUID, List<String>>();
        var producedPairs = new HashMap<String, AnalysisBatchOutput.OutputPair>();
        var duplicatedPairs = new HashSet<String>();
        if (produced != null)
            produced.pairs().forEach(pair -> {
                if (producedPairs.put(pair.candidateRef(), pair) != null) duplicatedPairs.add(pair.candidateRef());
            });
        var candidateRefs =
                expected.pairs().stream().map(AnalysisBatchInput.InputPair::ref).toList();
        List<String> coverageErrors =
                duplicatedGroup ? List.of("DUPLICATE_GROUP") : produced == null ? List.of("MISSING_GROUP") : List.of();
        List<String> groupErrors =
                coverageErrors.isEmpty() ? groupResultErrors(produced, candidateRefs) : coverageErrors;
        for (var pair : expected.pairs()) {
            var candidateId = UUID.fromString(resolve(batch, pair.ref()));
            if (!coverageErrors.isEmpty()) {
                invalid.put(candidateId, coverageErrors);
                continue;
            }
            if (duplicatedPairs.contains(pair.ref())) {
                invalid.put(candidateId, List.of("DUPLICATE_CANDIDATE"));
                continue;
            }
            var result = producedPairs.get(pair.ref());
            if (result == null) {
                invalid.put(candidateId, List.of("MISSING_CANDIDATE"));
                continue;
            }
            var allowed = new HashSet<String>();
            var pairEvents = new HashSet<String>();
            pairEvents.add(pair.sourceEventRef());
            pairEvents.add(expected.targetEventRef());
            pair.mechanismCandidates().forEach(path -> pairEvents.addAll(path.intermediateEventRefs()));
            var endpointEvents = Set.of(pair.sourceEventRef(), expected.targetEventRef());
            var mechanismClaimLegs = new HashSet<String>();
            pair.mechanismCandidates().forEach(path -> {
                var nodes = new ArrayList<String>();
                nodes.add(pair.sourceEventRef());
                nodes.addAll(path.intermediateEventRefs());
                nodes.add(expected.targetEventRef());
                for (var index = 1; index < nodes.size(); index++) {
                    mechanismClaimLegs.add(nodes.get(index - 1) + "\0" + nodes.get(index));
                }
            });
            evidence.forEach((ref, item) -> {
                // A relation claim is usable only for the direct pair or one exact adjacent leg of a retrieved path.
                var usable = item.relationClaim()
                        ? item.causeEventRef() != null
                                && item.effectEventRef() != null
                                && (endpointEvents.equals(Set.of(item.causeEventRef(), item.effectEventRef()))
                                        || mechanismClaimLegs.contains(
                                                item.causeEventRef() + "\0" + item.effectEventRef()))
                        : pairEvents.contains(item.eventRef());
                if (usable) allowed.add(ref);
            });
            var codes = result.assessment().violations(allowed, settings.assessmentLimits());
            if (codes.isEmpty()) {
                valid.put(
                        candidateId,
                        result.assessment().mapEvidence(ref -> PreparedBatch.evidenceIdOf(resolve(batch, ref))));
            } else {
                invalid.put(candidateId, codes);
            }
        }
        GroupResult groupResult = null;
        if (groupErrors.isEmpty()) {
            groupResult = new GroupResult(
                    ids(batch, produced.comparativeOrder()),
                    ids(batch, produced.competingCauses()),
                    produced.jointInfluenceSets().stream()
                            .map(set -> ids(batch, set))
                            .toList(),
                    produced.uncertainties());
        }
        return new GroupValidation(valid, invalid, groupResult, groupErrors);
    }

    private List<String> groupResultErrors(AnalysisBatchOutput.OutputGroup produced, List<String> own) {
        var errors = new ArrayList<String>();
        if (!subsetWithoutDuplicates(produced.comparativeOrder(), own)) errors.add("GROUP_RANKING_INVALID");
        if (!subsetWithoutDuplicates(produced.competingCauses(), own)) errors.add("COMPETING_CAUSES_INVALID");
        for (var set : produced.jointInfluenceSets()) {
            if (set.size() < 2 || !subsetWithoutDuplicates(set, own)) errors.add("JOINT_INFLUENCE_INVALID");
        }
        if (produced.uncertainties().stream().anyMatch(it -> it.isBlank() || it.length() > settings.maxTextChars())) {
            errors.add("TEXT_BOUNDS");
        }
        return errors.stream().distinct().sorted().toList();
    }

    private List<AnalysisBatchOutput.CrossGroupObservation> observations(
            PreparedBatch batch, AnalysisBatchOutput output, Map<String, AnalysisBatchInput.InputGroup> groups) {
        if (!settings.crossGroupObservationsEnabled()) return List.of();
        return output.observations().stream()
                .filter(observation -> {
                    if (observation.text().isBlank() || observation.text().length() > settings.maxTextChars())
                        return false;
                    Set<String> allowed = new HashSet<>();
                    for (var ref : observation.groupRefs()) {
                        var group = groups.get(ref);
                        if (group == null) return false;
                        group.pairs().forEach(pair -> allowed.add(pair.ref()));
                    }
                    // Observations may only point at existing pairs of the referenced groups, never form new ones.
                    return allowed.containsAll(observation.candidateRefs());
                })
                .toList();
    }

    private static boolean subsetWithoutDuplicates(List<String> refs, List<String> own) {
        return own.containsAll(refs) && new HashSet<>(refs).size() == refs.size();
    }

    private static List<UUID> ids(PreparedBatch batch, List<String> refs) {
        return refs.stream().map(ref -> UUID.fromString(resolve(batch, ref))).toList();
    }

    private static String resolve(PreparedBatch batch, String ref) {
        var value = batch.refs().get(ref);
        if (value == null) throw new IllegalStateException("unresolved local ref");
        return value;
    }
}
