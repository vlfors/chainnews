package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewVerdict;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * @deprecated Decodes schema v3 for the legacy adjudication fallback.
 * Use {@link FinalAdjudicationDecoder} for schema v4.
 */
@Deprecated
final class CausalModelReviewDecoder {
    private static final Set<String> FIELDS = Set.of(
            "outcome",
            "relationType",
            "confidence",
            "reasonCodes",
            "evidenceIds",
            "temporalBasis",
            "mechanismStatus",
            "alternativeCauseAssessment",
            "rationale");
    private final ObjectMapper objectMapper;

    CausalModelReviewDecoder(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    ModelReviewVerdict decode(String raw) {
        try {
            JsonNode node = objectMapper.readTree(raw);
            if (node == null || !node.isObject() || node.propertyNames().isEmpty()) invalid();
            if (!FIELDS.equals(node.propertyNames())) invalid();
            var outcome = CausalModelReviewOutcome.valueOf(requiredText(node, "outcome"));
            if (outcome == CausalModelReviewOutcome.TECHNICAL_BLOCKED) invalid();
            var confidence = node.get("confidence");
            if (confidence == null || !confidence.isNumber()) invalid();
            var codes = node.get("reasonCodes");
            if (codes == null || !codes.isArray()) invalid();
            var result = new ArrayList<String>();
            for (var code : codes) {
                if (!code.isTextual() || code.asText().isBlank()) invalid();
                result.add(code.asText());
            }
            var evidenceIds = strings(node, "evidenceIds");
            var relationType = node.get("relationType").isNull()
                    ? null
                    : CausalModelRelationType.valueOf(requiredText(node, "relationType"));
            return new ModelReviewVerdict(
                    outcome,
                    relationType,
                    confidence.asDouble(),
                    List.copyOf(result),
                    evidenceIds,
                    requiredText(node, "temporalBasis"),
                    requiredText(node, "mechanismStatus"),
                    requiredText(node, "alternativeCauseAssessment"),
                    requiredText(node, "rationale"));
        } catch (Exception invalid) {
            throw new CausalityContractException("invalid causal model review response");
        }
    }

    private static String requiredText(JsonNode node, String name) {
        var value = node.get(name);
        if (value == null || !value.isTextual() || value.asText().isBlank()) invalid();
        return value.asText();
    }

    private static List<String> strings(JsonNode node, String name) {
        var values = node.get(name);
        if (values == null || !values.isArray()) invalid();
        var result = new ArrayList<String>();
        for (var value : values) {
            if (!value.isTextual() || value.asText().isBlank()) invalid();
            result.add(value.asText());
        }
        if (result.isEmpty()) invalid();
        return List.copyOf(result);
    }

    private static void invalid() {
        throw new IllegalArgumentException("invalid review envelope");
    }
}
