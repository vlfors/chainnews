package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
import dev.vlfors.chainnews.causality.internal.application.analysis.ReviewSchemaException;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewVerdict;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Closed decoder for the v2 final verdict. Unknown fields are a technical failure. */
final class FinalAdjudicationDecoder {
    private static final List<String> FIELD_ORDER = List.of(
            "outcome",
            "relationType",
            "evidenceLevel",
            "direction",
            "directionEvidenceIds",
            "caseEvidenceIds",
            "counterEvidenceIds",
            "mechanismSteps",
            "alternatives",
            "temporalAssessment",
            "temporalEvidenceIds",
            "confidence",
            "reasonCodes",
            "rationale");
    private static final Set<String> FIELDS = Set.copyOf(FIELD_ORDER);
    private final ObjectMapper objectMapper;

    FinalAdjudicationDecoder(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    ModelReviewVerdict decode(String raw) {
        try {
            var node = objectMapper.readTree(raw);
            if (node == null || !node.isObject()) throw new ReviewSchemaException(List.of("response is not an object"));
            var names = node.propertyNames();
            var violations = new ArrayList<String>();
            for (var field : FIELD_ORDER) if (!names.contains(field)) violations.add("missing " + field);
            for (var name : names) if (!FIELDS.contains(name)) violations.add("unknown " + name);
            if (!violations.isEmpty()) throw new ReviewSchemaException(violations);
            var outcome = CausalModelReviewOutcome.valueOf(text(node, "outcome"));
            var relation = node.get("relationType").isNull()
                    ? null
                    : CausalModelRelationType.valueOf(text(node, "relationType"));
            var confidence = node.get("confidence");
            if (confidence == null || !confidence.isNumber()) invalid("confidence is not a number");
            var finalVerdict = new FinalAdjudication(
                    outcome,
                    relation,
                    FinalAdjudication.EvidenceLevel.valueOf(text(node, "evidenceLevel")),
                    FinalAdjudication.Direction.valueOf(text(node, "direction")),
                    strings(node, "directionEvidenceIds"),
                    strings(node, "caseEvidenceIds"),
                    strings(node, "counterEvidenceIds"),
                    steps(node),
                    alternatives(node),
                    FinalAdjudication.TemporalAssessment.valueOf(text(node, "temporalAssessment")),
                    strings(node, "temporalEvidenceIds"),
                    text(node, "rationale"));
            var evidence = new ArrayList<String>();
            evidence.addAll(finalVerdict.caseEvidenceIds());
            evidence.addAll(finalVerdict.directionEvidenceIds());
            evidence.addAll(finalVerdict.temporalEvidenceIds());
            if (evidence.isEmpty()) invalid("evidence is empty");
            return new ModelReviewVerdict(
                    outcome,
                    relation,
                    confidence.asDouble(),
                    strings(node, "reasonCodes"),
                    evidence,
                    finalVerdict.temporalAssessment().name(),
                    mechanismStatus(finalVerdict),
                    alternativeStatus(finalVerdict),
                    finalVerdict.rationale(),
                    finalVerdict);
        } catch (CausalityContractException failed) {
            throw failed;
        } catch (RuntimeException invalid) {
            var detail = invalid.getMessage() == null ? invalid.getClass().getSimpleName() : invalid.getMessage();
            throw new ReviewSchemaException(List.of(detail));
        }
    }

    private static String mechanismStatus(FinalAdjudication verdict) {
        if (verdict.mechanismSteps().stream()
                .anyMatch(step -> step.supportBasis() == FinalAdjudication.SupportBasis.CASE_EVIDENCE)) {
            return "FULLY_GROUNDED";
        }
        if (verdict.mechanismSteps().stream()
                .anyMatch(step -> step.supportBasis() == FinalAdjudication.SupportBasis.BACKGROUND_KNOWLEDGE)) {
            return "PARTIALLY_GROUNDED";
        }
        return "NOT_GROUNDED";
    }

    private static String alternativeStatus(FinalAdjudication verdict) {
        if (verdict.alternatives().stream()
                .anyMatch(item -> item.plausibility() == FinalAdjudication.Plausibility.MATERIAL)) {
            return "MATERIAL";
        }
        if (verdict.alternatives().stream()
                .anyMatch(item -> item.plausibility() == FinalAdjudication.Plausibility.LOWER)) {
            return "LOWER";
        }
        return "UNKNOWN";
    }

    private static List<FinalAdjudication.MechanismStep> steps(JsonNode node) {
        var values = node.get("mechanismSteps");
        if (values == null || !values.isArray()) invalid("mechanismSteps is not an array");
        var result = new ArrayList<FinalAdjudication.MechanismStep>();
        for (var step : values) {
            result.add(new FinalAdjudication.MechanismStep(
                    text(step, "description"),
                    FinalAdjudication.SupportBasis.valueOf(text(step, "supportBasis")),
                    strings(step, "evidenceIds")));
        }
        return List.copyOf(result);
    }

    private static List<FinalAdjudication.Alternative> alternatives(JsonNode node) {
        var values = node.get("alternatives");
        if (values == null || !values.isArray()) invalid("alternatives is not an array");
        var result = new ArrayList<FinalAdjudication.Alternative>();
        for (var item : values) {
            result.add(new FinalAdjudication.Alternative(
                    text(item, "description"),
                    FinalAdjudication.Plausibility.valueOf(text(item, "plausibility")),
                    strings(item, "evidenceIds")));
        }
        return List.copyOf(result);
    }

    private static String text(JsonNode node, String name) {
        var value = node.get(name);
        if (value == null || !value.isTextual() || value.asText().isBlank()) invalid(name + " is not text");
        return value.asText();
    }

    private static List<String> strings(JsonNode node, String name) {
        var values = node.get(name);
        if (values == null || !values.isArray()) invalid(name + " is not an array");
        var result = new ArrayList<String>();
        for (var value : values) {
            if (!value.isTextual() || value.asText().isBlank()) invalid(name + " contains a blank value");
            result.add(value.asText());
        }
        return List.copyOf(result);
    }

    private static void invalid(String reason) {
        throw new IllegalArgumentException(reason);
    }
}
