package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * REL-61: what a Terra/Sol review of a pair actually depends on, independent of the target group around it.
 * Two reviews with the same key would answer the same question, so the earlier verdict is reused instead of
 * paying the model again (and getting a different answer by chance).
 * <p>Includes: tier, model, prompt and schema versions; source and target facts; the pair's evidence catalog
 * (which mention and claim, not the per-analysis evidence ids); Luna's conclusion, recommended type, reason and
 * uncertainty codes, mechanism step support and the events cited by material alternatives; the temporal
 * assessment; the escalation reasons. Excludes the group input, chunking and Luna's free text.</p>
 * <p>{@link #VERSION_V3} is the final-verdict key. It follows the semantic prompt input: mechanism text,
 * every alternative, the structural evidence links and the structural verification report. A per-run
 * evidence id, analysis id, group, chunking and free text are not part of it.</p>
 */
public final class ModelReviewKey {
    /** @deprecated Legacy review key. Schema v4 uses {@link #VERSION_V3}. */
    @Deprecated
    public static final String VERSION = "model-review-key-v1";
    /** @deprecated Final-verdict key that does not cover the prompt input. {@link #VERSION_V3} replaces it. */
    @Deprecated
    public static final String VERSION_V2 = "model-review-key-v2";

    public static final String VERSION_V3 = "model-review-key-v5-claim-binding";
    public static final String FINAL_SCHEMA = "causal-adjudication-schema-v4";

    private ModelReviewKey() {}

    public static String ofReview(
            CausalAnalysisDetail detail,
            CausalModelTier tier,
            String model,
            String promptVersion,
            String schemaVersion,
            List<String> escalationReasonCodes,
            String verificationReportJson) {
        return FINAL_SCHEMA.equals(schemaVersion)
                ? v3(detail, tier, model, promptVersion, schemaVersion, escalationReasonCodes, verificationReportJson)
                : of(detail, tier, model, promptVersion, schemaVersion, escalationReasonCodes);
    }

    /** @deprecated Pre-v2 review key. Use {@link #ofReview} to select the key for the review schema. */
    @Deprecated
    public static String of(
            CausalAnalysisDetail detail,
            CausalModelTier tier,
            String model,
            String promptVersion,
            String schemaVersion,
            List<String> escalationReasonCodes) {
        return hash(VERSION, detail, tier, model, promptVersion, schemaVersion, escalationReasonCodes, false);
    }

    /** @deprecated Reproduces v2 keys without the full prompt input. Use {@link #ofReview} for new reviews. */
    @Deprecated
    public static String v2(
            CausalAnalysisDetail detail,
            CausalModelTier tier,
            String model,
            String promptVersion,
            String schemaVersion,
            List<String> escalationReasonCodes) {
        return hash(VERSION_V2, detail, tier, model, promptVersion, schemaVersion, escalationReasonCodes, true);
    }

    /** A v2 key never matches this key: the prompt input it omitted is now part of the question. */
    public static String v3(
            CausalAnalysisDetail detail,
            CausalModelTier tier,
            String model,
            String promptVersion,
            String schemaVersion,
            List<String> escalationReasonCodes,
            String verificationReportJson) {
        return CausalFingerprint.sha256(String.join(
                "|",
                partsV3(
                        detail,
                        tier,
                        model,
                        promptVersion,
                        schemaVersion,
                        escalationReasonCodes,
                        verificationReportJson)));
    }

    private static String hash(
            String version,
            CausalAnalysisDetail detail,
            CausalModelTier tier,
            String model,
            String promptVersion,
            String schemaVersion,
            List<String> escalationReasonCodes,
            boolean v2) {
        return CausalFingerprint.sha256(String.join(
                "|", parts(version, detail, tier, model, promptVersion, schemaVersion, escalationReasonCodes, v2)));
    }

    private static List<String> parts(
            String version,
            CausalAnalysisDetail detail,
            CausalModelTier tier,
            String model,
            String promptVersion,
            String schemaVersion,
            List<String> escalationReasonCodes,
            boolean v2) {
        Objects.requireNonNull(detail, "detail must not be null");
        var parts = new ArrayList<String>();
        parts.add(version);
        parts.add(tier.name());
        parts.add(String.valueOf(model));
        parts.add(String.valueOf(promptVersion));
        parts.add(String.valueOf(schemaVersion));
        parts.add(facts(detail.source()));
        parts.add(facts(detail.target()));
        parts.add(detail.evidenceCatalog().stream()
                .map(ModelReviewKey::catalog)
                .sorted()
                .collect(Collectors.joining(";")));
        var temporal = detail.temporal();
        parts.add(
                temporal == null
                        ? "-"
                        : temporal.relation() + "/" + temporal.plausibility() + "/" + temporal.policyVersion());
        parts.add(String.valueOf(detail.assessmentConclusion()));
        parts.add(String.valueOf(detail.recommendedRelationType()));
        parts.add(sorted(detail.reasonCodes()));
        parts.add(sorted(detail.uncertaintyCodes()));
        parts.add(detail.mechanismChain().stream()
                .sorted(Comparator.comparingInt(CausalAnalysisDetail.MechanismStep::sequence))
                .map(step -> String.valueOf(step.support()))
                .collect(Collectors.joining(",")));
        parts.add(materialAlternativeEvents(detail));
        parts.add(sorted(escalationReasonCodes));
        if (v2) {
            var proposition = detail.evidenceCatalog().stream().anyMatch(item -> "PROPOSITION".equals(item.claimKind()))
                    ? "2"
                    : "1";
            var temporalProvenance = temporal == null ? "-" : sorted(temporal.reasonCodes());
            var counter = detail.evidenceLinks().stream()
                    .filter(link ->
                            link.evidenceRole() != null && link.evidenceRole().contains("COUNTER"))
                    .map(link -> link.evidenceId() + "/" + link.evidenceRole())
                    .sorted()
                    .collect(Collectors.joining(";"));
            parts.add(proposition);
            parts.add(temporalProvenance);
            parts.add(counter);
            parts.add(unresolvedBinding(detail));
        }
        return parts;
    }

    private static String facts(CausalAnalysisDetail.EventSnapshot event) {
        return event == null ? "-" : event.eventId() + ":" + event.factsFingerprint();
    }

    private static String catalog(CausalAnalysisDetail.CatalogEvidence item) {
        return String.join(
                ",",
                String.valueOf(item.eventId()),
                String.valueOf(item.mentionId()),
                String.valueOf(item.provenanceFingerprint()),
                String.valueOf(item.kind()),
                String.valueOf(item.claimId()),
                String.valueOf(item.claimKind()),
                String.valueOf(item.hedged()),
                String.valueOf(item.claimBindingState()),
                String.valueOf(item.canonicalClaimEvidence()),
                String.valueOf(item.authorPresentsAsExplanation()),
                String.valueOf(item.polarity()));
    }

    private static String sorted(List<String> values) {
        return values == null ? "" : values.stream().sorted().collect(Collectors.joining(","));
    }

    /** Mention that is evidence but not yet a canonical event. Empty when every side is bound. */
    private static String unresolvedBinding(CausalAnalysisDetail detail) {
        return detail.evidenceCatalog().stream()
                .filter(item -> Boolean.FALSE.equals(item.canonicalClaimEvidence())
                        || item.claimBindingState() != null
                                && !"BOUND".equals(item.claimBindingState())
                                && !"LEGACY_BOUND".equals(item.claimBindingState())
                        || item.claimKind() != null && item.claimKind().contains("PENDING"))
                .map(item -> item.mentionId() + ":" + item.claimKind() + ":" + item.claimBindingState() + ":"
                        + item.canonicalClaimEvidence())
                .sorted()
                .collect(Collectors.joining(";"));
    }

    /**
     * @deprecated Compares historical v2 keys. Use {@link #changedV3Part} for current final verdicts.
     */
    @Deprecated
    public static String changedV2Part(
            CausalAnalysisDetail before,
            CausalAnalysisDetail after,
            CausalModelTier tier,
            String model,
            String promptVersion,
            String schemaVersion,
            List<String> escalationReasonCodes) {
        var left = parts(VERSION_V2, before, tier, model, promptVersion, schemaVersion, escalationReasonCodes, true);
        var right = parts(VERSION_V2, after, tier, model, promptVersion, schemaVersion, escalationReasonCodes, true);
        var names = List.of(
                "version",
                "tier",
                "model",
                "prompt",
                "schema",
                "sourceFacts",
                "targetFacts",
                "catalog",
                "temporal",
                "conclusion",
                "relationType",
                "reasons",
                "uncertainty",
                "mechanism",
                "alternatives",
                "escalation",
                "proposition",
                "temporalProvenance",
                "counterEvidence",
                "unresolvedBinding");
        for (var index = 0; index < left.size(); index++) {
            if (!left.get(index).equals(right.get(index))) return names.get(index);
        }
        return null;
    }

    /**
     * First material v3 part that differs. A per-run id or free-text rationale that is not in the key returns null.
     */
    public static String changedV3Part(
            CausalAnalysisDetail before,
            CausalAnalysisDetail after,
            CausalModelTier tier,
            String model,
            String promptVersion,
            String schemaVersion,
            List<String> escalationReasonCodes,
            String beforeReport,
            String afterReport) {
        var left = partsV3(before, tier, model, promptVersion, schemaVersion, escalationReasonCodes, beforeReport);
        var right = partsV3(after, tier, model, promptVersion, schemaVersion, escalationReasonCodes, afterReport);
        var names = List.of(
                "version",
                "tier",
                "model",
                "prompt",
                "schema",
                "sourceFacts",
                "targetFacts",
                "catalog",
                "temporal",
                "conclusion",
                "relationType",
                "reasons",
                "uncertainty",
                "mechanism",
                "alternatives",
                "escalation",
                "proposition",
                "temporalProvenance",
                "evidenceLinks",
                "unresolvedBinding",
                "retrievedMechanisms",
                "verification");
        for (var index = 0; index < left.size(); index++) {
            if (!left.get(index).equals(right.get(index))) return names.get(index);
        }
        return null;
    }

    private static List<String> partsV3(
            CausalAnalysisDetail detail,
            CausalModelTier tier,
            String model,
            String promptVersion,
            String schemaVersion,
            List<String> escalationReasonCodes,
            String verificationReportJson) {
        Objects.requireNonNull(detail, "detail must not be null");
        var parts = new ArrayList<String>();
        var temporal = detail.temporal();
        parts.add(VERSION_V3);
        parts.add(tier.name());
        parts.add(String.valueOf(model));
        parts.add(String.valueOf(promptVersion));
        parts.add(String.valueOf(schemaVersion));
        parts.add(facts(detail.source()));
        parts.add(facts(detail.target()));
        parts.add(detail.evidenceCatalog().stream()
                .map(ModelReviewKey::catalogV3)
                .sorted()
                .collect(Collectors.joining(";")));
        parts.add(
                temporal == null
                        ? "-"
                        : temporal.relation() + "/" + temporal.plausibility() + "/" + temporal.policyVersion());
        parts.add(String.valueOf(detail.assessmentConclusion()));
        parts.add(String.valueOf(detail.recommendedRelationType()));
        parts.add(sorted(detail.reasonCodes()));
        parts.add(sorted(detail.uncertaintyCodes()));
        parts.add(mechanism(detail));
        parts.add(alternatives(detail));
        parts.add(sorted(escalationReasonCodes));
        parts.add(
                detail.evidenceCatalog().stream().anyMatch(item -> "PROPOSITION".equals(item.claimKind())) ? "2" : "1");
        parts.add(temporal == null ? "-" : sorted(temporal.reasonCodes()));
        parts.add(evidenceLinks(detail));
        parts.add(unresolvedBinding(detail));
        parts.add(retrievedMechanisms(detail));
        if (verificationReportJson == null || verificationReportJson.isBlank()) {
            throw new IllegalArgumentException("verification material must not be blank");
        }
        parts.add(verificationReportJson);
        return parts;
    }

    private static String retrievedMechanisms(CausalAnalysisDetail detail) {
        return detail.retrievedMechanisms().stream()
                .map(path -> String.join(
                        "|",
                        path.intermediateEventIds().stream()
                                .map(String::valueOf)
                                .collect(Collectors.joining(",")),
                        stable(detail, path.evidenceIds()),
                        Integer.toString(path.retrievalRank())))
                .sorted()
                .collect(Collectors.joining(";"));
    }

    private static String catalogV3(CausalAnalysisDetail.CatalogEvidence item) {
        return String.join(
                ",",
                String.valueOf(item.eventId()),
                String.valueOf(item.mentionId()),
                String.valueOf(item.claimId()),
                String.valueOf(item.statement()),
                String.valueOf(item.causeEventId()),
                String.valueOf(item.effectEventId()),
                String.valueOf(item.provenanceFingerprint()),
                String.valueOf(item.kind()),
                String.valueOf(item.claimKind()),
                String.valueOf(item.hedged()),
                String.valueOf(item.claimBindingState()),
                String.valueOf(item.canonicalClaimEvidence()),
                String.valueOf(item.authorPresentsAsExplanation()),
                String.valueOf(item.polarity()));
    }

    private static String mechanism(CausalAnalysisDetail detail) {
        return detail.mechanismChain().stream()
                .sorted(Comparator.comparingInt(CausalAnalysisDetail.MechanismStep::sequence))
                .map(step -> String.join(
                        "|",
                        String.valueOf(step.sequence()),
                        String.valueOf(step.stepRef()),
                        String.valueOf(step.causeRef()),
                        String.valueOf(step.effectRef()),
                        String.valueOf(step.change()),
                        String.valueOf(step.support()),
                        sorted(step.uncertainties()),
                        stable(detail, step.evidenceIds())))
                .collect(Collectors.joining(";"));
    }

    private static String alternatives(CausalAnalysisDetail detail) {
        return detail.alternativeCauses().stream()
                .map(alternative -> String.join(
                        "|",
                        String.valueOf(alternative.description()),
                        String.valueOf(alternative.relativePlausibility()),
                        stable(detail, alternative.evidenceIds())))
                .sorted()
                .collect(Collectors.joining(";"));
    }

    private static String evidenceLinks(CausalAnalysisDetail detail) {
        return detail.evidenceLinks().stream()
                .map(link -> String.join(
                        "|",
                        stable(detail, List.of(link.evidenceId())),
                        String.valueOf(link.evidenceRole()),
                        String.valueOf(link.position()),
                        String.valueOf(link.targetKind()),
                        String.valueOf(link.targetRef()),
                        String.valueOf(link.assertionMode()),
                        String.valueOf(link.strength())))
                .sorted()
                .collect(Collectors.joining(";"));
    }

    /** Mention, claim, quote and pair ends. A per-run evidence id is kept only when the catalog has no item. */
    private static String stable(CausalAnalysisDetail detail, List<String> evidenceIds) {
        var byId = new HashMap<String, CausalAnalysisDetail.CatalogEvidence>();
        detail.evidenceCatalog().forEach(item -> {
            if (item.evidenceId() != null) byId.putIfAbsent(item.evidenceId(), item);
        });
        if (evidenceIds == null || evidenceIds.isEmpty()) return "";
        return evidenceIds.stream()
                .map(id -> {
                    var item = byId.get(id);
                    return item == null
                            ? "unresolved:" + id
                            : String.join(
                                    ",",
                                    String.valueOf(item.mentionId()),
                                    String.valueOf(item.claimId()),
                                    String.valueOf(item.statement()),
                                    String.valueOf(item.causeEventId()),
                                    String.valueOf(item.effectEventId()),
                                    String.valueOf(item.eventId()),
                                    String.valueOf(item.claimBindingState()),
                                    String.valueOf(item.canonicalClaimEvidence()));
                })
                .sorted()
                .collect(Collectors.joining(";"));
    }

    private static String materialAlternativeEvents(CausalAnalysisDetail detail) {
        var byEvidence = new HashMap<String, UUID>();
        detail.evidenceCatalog().forEach(item -> {
            if (item.evidenceId() != null && item.eventId() != null) byEvidence.put(item.evidenceId(), item.eventId());
        });
        return detail.alternativeCauses().stream()
                .filter(alternative -> "COMPARABLE".equals(alternative.relativePlausibility())
                        || "HIGHER".equals(alternative.relativePlausibility()))
                .flatMap(alternative -> alternative.evidenceIds().stream())
                .map(byEvidence::get)
                .filter(Objects::nonNull)
                .map(UUID::toString)
                .distinct()
                .sorted()
                .collect(Collectors.joining(","));
    }
}
