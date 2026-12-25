package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.internal.application.port.VerificationReportMaterializer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;

/** Adapter-side parsing keeps JSON/framework types out of the application layer. */
public final class JacksonVerificationReportMaterializer implements VerificationReportMaterializer {
    private final ObjectMapper json;

    public JacksonVerificationReportMaterializer(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public String material(String report) {
        if (report == null || report.isBlank())
            throw new IllegalArgumentException("verification report must not be blank");
        final JsonNode root;
        try {
            root = json.readTree(report);
        } catch (RuntimeException failed) {
            throw new IllegalArgumentException("verification report is not JSON", failed);
        }
        return String.join(
                "|",
                text(root, "verificationPolicyVersion"),
                text(root, "temporalOutcome"),
                check(root, "temporal"),
                check(root, "evidence"),
                check(root, "mechanism"),
                check(root, "alternatives"),
                check(root, "consistency"),
                facts(root.path("facts")),
                refs(root.path("evidenceRefs")));
    }

    private static String check(JsonNode root, String name) {
        var node = root.path(name);
        return name + "=" + text(node, "verdict") + ":" + values(node.path("reasonCodes"));
    }

    private static String facts(JsonNode facts) {
        return String.join(
                "/",
                text(facts, "contractSupported"),
                text(facts, "identityViolated"),
                text(facts, "assessmentConclusion"),
                text(facts, "recommendedRelationType"),
                values(facts.path("upstreamReasonCodes")),
                values(facts.path("unknownUpstreamCodes")),
                values(facts.path("blockingUncertaintyCodes")),
                text(facts, "qualityStatus"),
                values(facts.path("steps")),
                values(facts.path("alternatives")),
                text(facts, "explicitClaimOrder"));
    }

    private static String refs(JsonNode refs) {
        if (!refs.isArray()) return "";
        var lines = new ArrayList<String>();
        refs.forEach(ref -> lines.add(String.join(
                ",",
                text(ref, "eventId"),
                text(ref, "mentionId"),
                text(ref, "provenanceFingerprint"),
                text(ref, "evidenceRole"),
                text(ref, "position"),
                text(ref, "targetKind"),
                text(ref, "targetRef"),
                text(ref, "assertionMode"),
                text(ref, "strength"),
                text(ref, "resolutionStatus"))));
        lines.sort(String::compareTo);
        return String.join(";", lines);
    }

    private static String values(JsonNode node) {
        if (!node.isArray()) return "";
        var values = new ArrayList<String>();
        node.forEach(item -> values.add(item.asString()));
        values.sort(String::compareTo);
        return String.join(",", values);
    }

    private static String text(JsonNode node, String field) {
        var value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "-" : value.asString();
    }
}
