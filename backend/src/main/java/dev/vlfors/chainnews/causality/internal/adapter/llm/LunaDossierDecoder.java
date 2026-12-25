package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import dev.vlfors.chainnews.causality.internal.application.analysis.LunaDossier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** @deprecated Reads standalone Luna dossiers from v4. Use {@link CausalResponseDecoder} for current batches. */
@Deprecated
public final class LunaDossierDecoder {
    private static final Set<String> FIELDS =
            Set.of("direction", "caseEvidenceIds", "backgroundEvidenceIds", "rationale");
    private final ObjectMapper objectMapper;

    public LunaDossierDecoder(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public LunaDossier decode(String raw) {
        try {
            JsonNode node = objectMapper.readTree(raw);
            if (node == null || !node.isObject() || !FIELDS.equals(node.propertyNames())) invalid();
            return new LunaDossier(
                    FinalAdjudication.Direction.valueOf(text(node, "direction")),
                    strings(node, "caseEvidenceIds"),
                    strings(node, "backgroundEvidenceIds"),
                    text(node, "rationale"));
        } catch (CausalityContractException failed) {
            throw failed;
        } catch (RuntimeException invalid) {
            throw new CausalityContractException("invalid Luna dossier");
        }
    }

    private static String text(JsonNode node, String name) {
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
        return List.copyOf(result);
    }

    private static void invalid() {
        throw new IllegalArgumentException("invalid dossier envelope");
    }
}
