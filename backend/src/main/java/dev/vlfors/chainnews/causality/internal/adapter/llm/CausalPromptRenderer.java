package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchInput;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Renders the stable prefix and the dynamic suffix. Statements are reduced to plain text:
 * markup and control characters are stripped and length is bounded; they stay framed as
 * untrusted data. Only batch-local refs reach the model.
 */
public final class CausalPromptRenderer {
    private static final Pattern MARKUP = Pattern.compile("<[^>]{0,200}>");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final int MAX_STATEMENT_CHARS = 600;

    private final CausalPromptResources resources;
    private final ObjectMapper objectMapper;

    public CausalPromptRenderer(CausalPromptResources resources, ObjectMapper objectMapper) {
        this.resources = resources;
        this.objectMapper = objectMapper;
    }

    public String system() {
        return resources.stablePrefix();
    }

    public String user(AnalysisBatchInput input) {
        return resources.userTemplate().replace("{{INPUT_JSON}}", objectMapper.writeValueAsString(payload(input)));
    }

    public String repair(List<String> errors, String response) {
        var bounded = response == null ? "" : response.length() > 20_000 ? response.substring(0, 20_000) : response;
        return resources
                .repairTemplate()
                .replace("{{ERRORS}}", String.join("\n", errors))
                .replace("{{RESPONSE}}", bounded);
    }

    Map<String, Object> payload(AnalysisBatchInput input) {
        var payload = new LinkedHashMap<String, Object>();
        var evidenceByRef = input.evidence().stream()
                .collect(Collectors.toMap(AnalysisBatchInput.CatalogEvidence::ref, Function.identity()));
        payload.put(
                "events",
                input.events().stream()
                        .map(event -> {
                            var item = new LinkedHashMap<String, Object>();
                            item.put("ref", event.ref());
                            item.put("type", event.eventType());
                            item.put("lifecycle", event.time().lifecycle().name());
                            item.put(
                                    "start",
                                    event.time().start() == null
                                            ? null
                                            : event.time().start().toString());
                            item.put(
                                    "endExclusive",
                                    event.time().endExclusive() == null
                                            ? null
                                            : event.time().endExclusive().toString());
                            item.put("granularity", event.time().granularity().name());
                            if (event.time().temporalKind() != null)
                                item.put("temporalKind", event.time().temporalKind());
                            if (event.time().observationTime() != null) {
                                item.put(
                                        "observationTime",
                                        event.time().observationTime().toString());
                            }
                            if (event.time().relativeOrder() != null)
                                item.put("relativeOrder", event.time().relativeOrder());
                            item.put(
                                    "entities",
                                    event.entities().stream()
                                            .map(entity -> Map.of("ref", entity.ref(), "role", entity.role()))
                                            .toList());
                            return item;
                        })
                        .toList());
        payload.put(
                "evidence",
                input.evidence().stream()
                        .map(evidence -> {
                            var item = new LinkedHashMap<String, Object>();
                            item.put("ref", evidence.ref());
                            item.put("eventRef", evidence.eventRef());
                            item.put("publisher", plain(evidence.publisher(), 80));
                            item.put("publishedAt", evidence.publishedAt().toString());
                            item.put("language", plain(evidence.language(), 16));
                            item.put("statement", plain(evidence.statement(), MAX_STATEMENT_CHARS));
                            if (evidence.relationClaim()) {
                                item.put("kind", evidence.kind());
                                item.put("causeEventRef", evidence.causeEventRef());
                                item.put("effectEventRef", evidence.effectEventRef());
                                item.put("claimKind", evidence.claimKind());
                                item.put("hedged", evidence.hedged());
                                item.put("attribution", evidence.attribution());
                                if (evidence.attributedTo() != null)
                                    item.put("attributedTo", plain(evidence.attributedTo(), 120));
                                item.put("cue", plain(evidence.cue(), 100));
                                if (evidence.mechanism() != null
                                        && !evidence.mechanism().isBlank()) {
                                    item.put("mechanism", plain(evidence.mechanism(), 400));
                                }
                                if (evidence.contractVersion() != null && evidence.contractVersion() == 2) {
                                    item.put("authorPresentsAsExplanation", evidence.authorPresentsAsExplanation());
                                    item.put("polarity", evidence.polarity());
                                    item.put("contractVersion", evidence.contractVersion());
                                    item.put("bindingState", evidence.bindingState());
                                    item.put("canonicalEvidence", evidence.canonicalEvidence());
                                }
                            }
                            return item;
                        })
                        .toList());
        payload.put(
                "groups",
                input.groups().stream()
                        .map(group -> {
                            var item = new LinkedHashMap<String, Object>();
                            item.put("ref", group.ref());
                            item.put("targetEventRef", group.targetEventRef());
                            item.put("chunk", group.chunkIndex() + 1 + "/" + group.chunkCount());
                            item.put(
                                    "pairs",
                                    group.pairs().stream()
                                            .map(pair -> {
                                                var value = new LinkedHashMap<String, Object>();
                                                value.put("ref", pair.ref());
                                                value.put("sourceEventRef", pair.sourceEventRef());
                                                value.put("rank", pair.rank());
                                                value.put(
                                                        "temporal",
                                                        pair.temporalRelation() + "/" + pair.temporalPlausibility());
                                                value.put(
                                                        "mechanismCandidates",
                                                        pair.mechanismCandidates().stream()
                                                                .map(path -> mechanism(
                                                                        path,
                                                                        pair.sourceEventRef(),
                                                                        group.targetEventRef(),
                                                                        evidenceByRef))
                                                                .toList());
                                                return value;
                                            })
                                            .toList());
                            return item;
                        })
                        .toList());
        payload.put("qualityHints", input.qualityHints());
        payload.put("crossGroupObservations", input.crossGroupObservations());
        return payload;
    }

    private static Map<String, Object> mechanism(
            AnalysisBatchInput.InputMechanismPath path,
            String source,
            String target,
            Map<String, AnalysisBatchInput.CatalogEvidence> evidenceByRef) {
        var nodes = new ArrayList<String>();
        nodes.add(source);
        nodes.addAll(path.intermediateEventRefs());
        nodes.add(target);
        var legs = new ArrayList<Map<String, Object>>();
        for (int index = 1; index < nodes.size(); index++) {
            var cause = nodes.get(index - 1);
            var effect = nodes.get(index);
            var claims = path.evidenceRefs().stream()
                    .filter(ref -> {
                        var evidence = evidenceByRef.get(ref);
                        return evidence != null
                                && evidence.relationClaim()
                                && canonicalClaim(evidence)
                                && cause.equals(evidence.causeEventRef())
                                && effect.equals(evidence.effectEventRef());
                    })
                    .toList();
            var leg = new LinkedHashMap<String, Object>();
            leg.put("causeEventRef", cause);
            leg.put("effectEventRef", effect);
            leg.put("relationClaimEvidenceRefs", claims);
            leg.put("evidenceState", claims.isEmpty() ? "FACT_INFERENCE_CANDIDATE" : "SOURCE_GROUNDED");
            legs.add(Map.copyOf(leg));
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("intermediateEventRefs", path.intermediateEventRefs());
        result.put("evidenceRefs", path.evidenceRefs());
        result.put("legs", List.copyOf(legs));
        result.put("retrievalRank", path.retrievalRank());
        return Map.copyOf(result);
    }

    private static boolean canonicalClaim(AnalysisBatchInput.CatalogEvidence evidence) {
        if (Boolean.FALSE.equals(evidence.canonicalEvidence())) return false;
        return evidence.bindingState() == null
                || "BOUND".equals(evidence.bindingState())
                || "LEGACY_BOUND".equals(evidence.bindingState());
    }

    static String plain(String text, int maxChars) {
        var cleaned = SPACES.matcher(
                        CONTROL.matcher(MARKUP.matcher(text).replaceAll(" ")).replaceAll(" "))
                .replaceAll(" ")
                .strip();
        return cleaned.length() > maxChars ? cleaned.substring(0, maxChars) : cleaned;
    }
}
