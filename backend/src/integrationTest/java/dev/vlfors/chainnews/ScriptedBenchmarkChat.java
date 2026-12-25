package dev.vlfors.chainnews;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/** Offline extraction, embedding and causal review for the current benchmark. */
final class ScriptedBenchmarkChat implements ChatModel {
    private static final Pattern ARTICLE_DATE = Pattern.compile(
            "(?:January|February|March|April|May|June|July|August|September|October|November|December) \\d{1,2}, \\d{4}");
    private static final DateTimeFormatter ARTICLE_DATE_FORMAT =
            DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.ENGLISH);
    private final JsonMapper json = JsonMapper.builder().build();
    private volatile JsonNode slice;
    private final List<String> stages = new CopyOnWriteArrayList<>();
    private final List<String> failures = new CopyOnWriteArrayList<>();
    private final List<Map<String, Object>> mechanismDiagnostics = new CopyOnWriteArrayList<>();
    private final Map<String, String> fixtureArticleByRuntimeId = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> fixtureArticlesByEventId = new ConcurrentHashMap<>();
    private final Map<String, String> fixtureEventTypeById = new ConcurrentHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();

    ScriptedBenchmarkChat(JsonNode slice) {
        this.slice = slice;
    }

    static JsonNode readSet() {
        return CausalBenchmarkFixtures.read(CausalBenchmarkFixtures.DEFAULT_SET);
    }

    static JsonNode readSet(Path path) {
        try {
            return JsonMapper.builder().build().readTree(Files.readString(path));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    List<String> stages() {
        return List.copyOf(stages);
    }

    List<Map<String, Object>> mechanismDiagnostics() {
        return List.copyOf(mechanismDiagnostics);
    }

    int calls() {
        return calls.get();
    }

    List<String> failures() {
        return List.copyOf(failures);
    }

    void useSlice(JsonNode nextSlice) {
        slice = nextSlice;
        fixtureArticleByRuntimeId.clear();
        fixtureArticlesByEventId.clear();
        fixtureEventTypeById.clear();
    }

    void registerArticle(String fixtureId, UUID runtimeId) {
        fixtureArticleByRuntimeId.put(runtimeId.toString(), fixtureId);
    }

    void registerEvent(String fixtureId, String eventId, String eventType) {
        fixtureArticlesByEventId
                .computeIfAbsent(eventId, ignored -> ConcurrentHashMap.newKeySet())
                .add(fixtureId);
        fixtureEventTypeById.put(eventId, eventType);
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        var system = prompt.getInstructions().getFirst().getText();
        var user = prompt.getInstructions().getLast().getText();
        calls.incrementAndGet();
        stages.add(stage(system));
        try {
            return new ChatResponse(List.of(new Generation(new AssistantMessage(response(system, user)))));
        } catch (RuntimeException failure) {
            failures.add(failure.getClass().getSimpleName() + ": " + failure.getMessage());
            throw failure;
        }
    }

    @Override
    public ChatOptions getOptions() {
        return ChatOptions.builder().build();
    }

    private String response(String system, String user) {
        if (system.contains("CHAINNEWS_FINAL_PATH_LEG_REVIEW_V")) return finalPathLegReview(user);
        if (system.contains("Required-Role Repair")) return "{\"patches\":[]}";
        if (system.contains("Causal Endpoint Recovery")) return causalEndpointRecovery(user);
        if (system.contains("Event Coverage Audit")) return "{\"eventMentions\":[]}";
        if (system.contains("You already received the event mentions")) return proposition(user);
        if (isExtractionPrompt(system)) return extraction(user);
        if (system.contains("Do not reconsider the decision.")) return adjudication(user);
        if (system.contains("final reviewer")) return adjudication(user);
        if (system.contains("Causal hypothesis assessment")) return analysis(user);
        throw new IllegalStateException(
                "unscripted prompt: " + system.lines().findFirst().orElse(system));
    }

    private static String stage(String system) {
        if (system.contains("CHAINNEWS_FINAL_PATH_LEG_REVIEW_V")) return "final-path-leg-review";
        if (system.contains("Required-Role Repair")) return "required-role-repair";
        if (system.contains("Causal Endpoint Recovery")) return "causal-endpoint-recovery";
        if (system.contains("Event Coverage Audit")) return "coverage";
        if (system.contains("You already received the event mentions")) return "proposition";
        if (isExtractionPrompt(system)) return "extraction";
        if (system.contains("Do not reconsider the decision.")) return "review-repair";
        if (system.contains("final reviewer")) return "review";
        if (system.contains("Causal hypothesis assessment")) return "analysis";
        return "unknown";
    }

    private String finalPathLegReview(String user) {
        var request = json.readTree(user);
        var role = request.path("role").asString();
        var sourceEvidence = request.path("dossier").path("source").path("evidence");
        var targetEvidence = request.path("dossier").path("target").path("evidence");
        if (sourceEvidence.isEmpty() || targetEvidence.isEmpty()) {
            throw new IllegalStateException("scripted final-path dossier has no endpoint evidence");
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("role", role);
        result.put("outcome", "ACCEPT");
        result.put("relationType", "CONTRIBUTES_TO");
        result.put("evidenceLevel", "SUPPORTED");
        result.put("confidence", 0.82);
        result.put("reasonCodes", List.of("CASE_GROUNDED_ADJACENT_LEG"));
        result.put(
                "evidenceIds",
                List.of(
                        sourceEvidence.get(0).path("evidenceId").asString(),
                        targetEvidence.get(0).path("evidenceId").asString()));
        result.put("rationale", "The scripted case oracle confirms the adjacent directed contribution.");
        result.put(
                "structuredAssessment",
                Map.of(
                        "sourceGrounding", "SUPPORTED",
                        "targetGrounding", "SUPPORTED",
                        "temporalOrder", "SUPPORTED",
                        "concreteMechanism", "SUPPORTED",
                        "carrierContinuity", "SUPPORTED",
                        "contradiction", "ABSENT",
                        "materialAlternative", "ABSENT",
                        "contradictionEvidenceIds", List.of(),
                        "materialAlternativeEvidenceIds", List.of()));
        return json.writeValueAsString(result);
    }

    private static boolean isExtractionPrompt(String system) {
        return system.contains("Event Extraction") || system.contains("Event Mention Extraction");
    }

    private String extraction(String user) {
        var article = article(user);
        var payload = json.readTree(user.substring(user.indexOf('{'), user.lastIndexOf('}') + 1));
        var mentions = new ArrayList<Object>();
        var claims = new ArrayList<Object>();
        var index = 1;
        var expectedIndex = 0;
        for (var expected : article.path("expectedMentions")) {
            var statement = expected.path("statement").asString();
            var type = expected.path("type").asString();
            if (isRecoverableSourceClaimCause(article, expectedIndex, type)) {
                expectedIndex++;
                continue;
            }
            var segment = segmentId(payload, statement);
            var key = "E" + index;
            // A later article's grounded cause restatement does not date the original event. Keeping that
            // side UNKNOWN lets the resolver bind it to the earlier, dated source event by semantic identity.
            var time = index == 1 ? mentionedTime(payload) : unknownTime();
            mentions.add(mention(
                    key, type, statement, arguments(article, type, statement, segment, payload, false), segment, time));
            index++;
            expectedIndex++;
        }
        return json.writeValueAsString(Map.of("eventMentions", mentions, "relationClaims", claims));
    }

    /**
     * Exercises the production recovery boundary: the initial fixture response omits grounded cause
     * restatements from frozen source claims, and only this pass is allowed to put them back.
     */
    private String causalEndpointRecovery(String user) {
        var article = article(user);
        var payload = json.readTree(user.substring(user.indexOf('{'), user.lastIndexOf('}') + 1));
        var mentions = new ArrayList<Object>();
        var key = 1;
        var expectedIndex = 0;
        for (var expected : article.path("expectedMentions")) {
            var statement = expected.path("statement").asString();
            var type = expected.path("type").asString();
            if (!isRecoverableSourceClaimCause(article, expectedIndex++, type)) continue;
            var segment = segmentId(payload, statement);
            mentions.add(mention(
                    "R" + key++,
                    type,
                    statement,
                    arguments(article, type, statement, segment, payload, true),
                    segment,
                    unknownTime()));
        }
        return json.writeValueAsString(Map.of("eventMentions", mentions));
    }

    private boolean isRecoverableSourceClaimCause(JsonNode article, int expectedIndex, String type) {
        if (expectedIndex == 0) return false;
        for (var pair : slice.path("pairs")) {
            if (!article.path("id").asString().equals(pair.path("effect").asString())) continue;
            if (!explicitSourceClaim(pair)) continue;
            if (contains(pair.path("causeTypes"), type)) return true;
        }
        return false;
    }

    private static boolean contains(JsonNode values, String expected) {
        for (var value : values) if (expected.equals(value.asString())) return true;
        return false;
    }

    private static Map<String, Object> proposition(String causeKey, String effectKey, Span evidence) {
        var claim = new LinkedHashMap<String, Object>();
        claim.put("causeKey", causeKey);
        claim.put("effectKey", effectKey);
        claim.put("kind", null);
        claim.put("authorPresentsAsExplanation", true);
        claim.put("polarity", "SUPPORTS");
        claim.put("attribution", "AUTHOR");
        claim.put("hedged", false);
        claim.put("negated", false);
        claim.put("evidence", List.of(Map.of("segmentId", evidence.segmentId(), "quote", evidence.text())));
        return claim;
    }

    /** Returns every frozen positive source claim whose two recovered mention endpoints are present. */
    private String proposition(String user) {
        var article = article(user);
        var payload = json.readTree(user.substring(user.indexOf('{'), user.lastIndexOf('}') + 1));
        var keysByStatement = new LinkedHashMap<String, String>();
        var statementsByKey = new LinkedHashMap<String, String>();
        for (var mention : payload.path("extractedMentions")) {
            keysByStatement.put(
                    mention.path("statement").asString(), mention.path("key").asString());
            statementsByKey.put(
                    mention.path("key").asString(), mention.path("statement").asString());
        }
        var claims = new ArrayList<Object>();
        for (var pair : slice.path("pairs")) {
            if (!article.path("id").asString().equals(pair.path("effect").asString())) continue;
            if (!explicitSourceClaim(pair)) continue;
            var causeKey = keyForType(article, keysByStatement, pair.path("causeTypes"), 1);
            var effectKey = keyForType(article, keysByStatement, pair.path("effectTypes"), 0);
            if (causeKey != null && effectKey != null && !causeKey.equals(effectKey)) {
                claims.add(proposition(causeKey, effectKey, causalEvidence(payload, statementsByKey.get(causeKey))));
            }
        }
        return json.writeValueAsString(Map.of("relationClaims", claims));
    }

    private static String keyForType(
            JsonNode article, Map<String, String> keysByStatement, JsonNode types, int firstExpectedIndex) {
        for (var index = firstExpectedIndex;
                index < article.path("expectedMentions").size();
                index++) {
            var expected = article.path("expectedMentions").get(index);
            if (!contains(types, expected.path("type").asString())) continue;
            var key = keysByStatement.get(expected.path("statement").asString());
            if (key != null) return key;
        }
        return null;
    }

    private static boolean explicitSourceClaim(JsonNode pair) {
        if (pair.has("explicitEndToEndClaim"))
            return pair.path("explicitEndToEndClaim").asBoolean(false);
        var label = pair.path("label").asString();
        return "REPORTED".equals(label) || "SUPPORTED".equals(label);
    }

    private JsonNode article(String user) {
        var found = articles(user);
        if (found.size() != 1) {
            throw new IllegalStateException("expected one article in the prompt, found " + found.size());
        }
        return found.getFirst();
    }

    private List<JsonNode> articles(String user) {
        var found = new ArrayList<JsonNode>();
        for (var article : slice.path("articles")) {
            if (user.contains(article.path("title").asString())) found.add(article);
        }
        return found;
    }

    private String analysis(String user) {
        var payload = json.readTree(user.substring(user.indexOf('{'), user.lastIndexOf('}') + 1));
        var groups = new ArrayList<String>();
        for (var group : payload.path("groups")) {
            var pairs = new ArrayList<String>();
            for (var pair : group.path("pairs")) {
                var sourceRef = pair.path("sourceEventRef").asString();
                var targetRef = group.path("targetEventRef").asString();
                var gold = expectedPair(payload, sourceRef, targetRef);
                var expected = pairExpectedDecision(gold);
                var evidenceRef = firstEvidenceRef(payload.path("evidence"), sourceRef, targetRef);
                if (("ACCEPT".equals(expected) || "REVIEW_REJECT".equals(expected)) && evidenceRef != null) {
                    var implicit = gold != null
                            && "IMPLICIT_MECHANISM"
                                    .equals(gold.path("inferenceMode").asString());
                    var mechanismPath = implicit ? matchingMechanismPath(payload, pair, gold) : null;
                    if (implicit && mechanismPath == null) {
                        pairs.add(undetermined(pair.path("ref").asString(), "grounded path was not supplied"));
                    } else {
                        pairs.add(supported(payload, pair, sourceRef, targetRef, mechanismPath));
                    }
                } else {
                    var conclusion = "NOT_ACCEPT".equals(expected) ? "NOT_SUPPORTED" : "UNDETERMINED";
                    var reasons = "NOT_ACCEPT".equals(expected) ? "[\"INSUFFICIENT_EVIDENCE\"]" : "[]";
                    pairs.add("""
                            {"candidateRef":"%s","recommendedRelationType":null,"assessmentConclusion":"%s",
                            "reasonCodes":%s,"confidence":0.2,"mechanismChain":[],"evidenceLinks":[],
                            "alternativeCauses":[],"assumptions":[],"uncertaintyCodes":["NO_COUNTER_EVIDENCE_PROVIDED"],
                            "uncertainties":["scripted"],"rationale":"Scripted fixture oracle does not accept the pair."}
                            """.formatted(pair.path("ref").asString(), conclusion, reasons));
                }
            }
            groups.add("""
                    {"groupRef":"%s","pairs":[%s],"comparativeOrder":[],"competingCauses":[],
                    "jointInfluenceSets":[],"uncertainties":[]}
                    """.formatted(group.path("ref").asString(), String.join(",", pairs)));
        }
        return "{\"groups\":[" + String.join(",", groups) + "],\"crossGroupObservations\":[]}";
    }

    private String supported(
            JsonNode payload, JsonNode candidate, String sourceRef, String targetRef, JsonNode mechanismPath) {
        var steps = new ArrayList<Map<String, Object>>();
        var links = new ArrayList<Map<String, Object>>();
        if (mechanismPath != null) {
            var sourceEvidence = firstEvidenceRefForEvent(payload.path("evidence"), sourceRef);
            var targetEvidence = firstEvidenceRefForEvent(payload.path("evidence"), targetRef);
            var intermediateRefs = new ArrayList<String>();
            mechanismPath.path("intermediateEventRefs").forEach(ref -> intermediateRefs.add(ref.asString()));
            if (intermediateRefs.isEmpty()
                    && !mechanismPath.path("intermediateEventRef").asString().isBlank()) {
                intermediateRefs.add(mechanismPath.path("intermediateEventRef").asString());
            }
            var allowed = new LinkedHashSet<String>();
            mechanismPath.path("evidenceRefs").forEach(ref -> allowed.add(ref.asString()));
            var middleEvidence = intermediateRefs.stream()
                    .map(ref -> evidenceRefsForEvent(payload.path("evidence"), ref, allowed))
                    .toList();
            if (sourceEvidence == null
                    || targetEvidence == null
                    || intermediateRefs.isEmpty()
                    || middleEvidence.stream().anyMatch(List::isEmpty)) {
                return undetermined(candidate.path("ref").asString(), "grounded path evidence was incomplete");
            }
            for (int index = 0; index <= intermediateRefs.size(); index++) {
                var refs = new LinkedHashSet<String>();
                if (index == 0) refs.add(sourceEvidence);
                else refs.addAll(middleEvidence.get(index - 1));
                if (index == intermediateRefs.size()) refs.add(targetEvidence);
                else refs.addAll(middleEvidence.get(index));
                var cause = index == 0 ? "SOURCE" : "m" + index;
                var effect = index == intermediateRefs.size() ? "TARGET" : "m" + (index + 1);
                var stepRefs = List.copyOf(refs);
                steps.add(step(
                        index + 1, cause, effect, "The ordered case evidence supports this mechanism step.", stepRefs));
                addLinks(links, stepRefs, "s" + (index + 1));
            }
        } else {
            var evidence = firstEvidenceRef(payload.path("evidence"), sourceRef, targetRef);
            steps.add(step(1, "SOURCE", "TARGET", "Case evidence supports the directed pair.", List.of(evidence)));
            addLinks(links, List.of(evidence), "s1");
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("candidateRef", candidate.path("ref").asString());
        result.put("recommendedRelationType", "CONTRIBUTES_TO");
        result.put("assessmentConclusion", "SUPPORTED");
        result.put("reasonCodes", List.of("MECHANISM_GROUNDED"));
        result.put("confidence", 0.9);
        result.put("mechanismChain", steps);
        result.put("evidenceLinks", links);
        result.put("alternativeCauses", List.of());
        result.put("assumptions", List.of());
        result.put("uncertaintyCodes", List.of("NO_COUNTER_EVIDENCE_PROVIDED"));
        result.put("uncertainties", List.of());
        result.put("rationale", "Deterministic scripted roles found case-grounded support.");
        return json.writeValueAsString(result);
    }

    private JsonNode matchingMechanismPath(JsonNode payload, JsonNode candidate, JsonNode gold) {
        var intermediateArticles = new LinkedHashSet<String>();
        for (var evidence : gold.path("mechanismEvidence")) {
            var article = evidence.path("article").asString();
            if (!article.equals(gold.path("cause").asString())
                    && !article.equals(gold.path("effect").asString())) {
                intermediateArticles.add(article);
            }
        }
        var observed = new ArrayList<Map<String, Object>>();
        for (var path : candidate.path("mechanismCandidates")) {
            var articles = new LinkedHashSet<String>();
            for (var ref : path.path("evidenceRefs")) {
                var article = articleForEvidenceRef(payload.path("evidence"), ref.asString());
                if (article != null) articles.add(article);
                if (article != null && intermediateArticles.contains(article)) return path;
            }
            observed.add(Map.of(
                    "intermediateCount", path.path("intermediateEventRefs").size(),
                    "evidenceArticles", List.copyOf(articles),
                    "evidenceCount", path.path("evidenceRefs").size(),
                    "retrievalRank", path.path("retrievalRank").asInt()));
        }
        mechanismDiagnostics.add(Map.of(
                "pairId", gold.path("id").asString(),
                "expectedIntermediateArticles", List.copyOf(intermediateArticles),
                "paths", List.copyOf(observed)));
        return null;
    }

    private String articleForEvidenceRef(JsonNode evidence, String evidenceRef) {
        for (var item : evidence) {
            if (evidenceRef.equals(item.path("ref").asString())) {
                return articleForStatement(item.path("statement").asString());
            }
        }
        return null;
    }

    private static List<String> evidenceRefsForEvent(JsonNode evidence, String eventRef, Set<String> allowed) {
        var result = new ArrayList<String>();
        for (var item : evidence) {
            if (eventRef.equals(item.path("eventRef").asString())
                    && allowed.contains(item.path("ref").asString())) {
                result.add(item.path("ref").asString());
            }
        }
        return List.copyOf(result);
    }

    private static Map<String, Object> step(
            int sequence, String cause, String effect, String change, List<String> evidenceRefs) {
        return Map.of(
                "sequence",
                sequence,
                "causeRef",
                cause,
                "effectRef",
                effect,
                "change",
                change,
                "evidenceRefs",
                evidenceRefs,
                "support",
                "SUPPORTED",
                "uncertainties",
                List.of());
    }

    private static void addLinks(List<Map<String, Object>> links, List<String> evidenceRefs, String stepRef) {
        for (var evidenceRef : evidenceRefs) {
            links.add(Map.of(
                    "evidenceRef",
                    evidenceRef,
                    "evidenceRole",
                    "MECHANISM_STATEMENT",
                    "position",
                    "SUPPORTS",
                    "targetKind",
                    "MECHANISM_STEP",
                    "targetRef",
                    stepRef,
                    "assertionMode",
                    "IMPLICIT",
                    "strength",
                    "STRONG",
                    "rationale",
                    "Case evidence grounds this mechanism step."));
        }
    }

    private static String undetermined(String candidateRef, String reason) {
        return """
                {"candidateRef":"%s","recommendedRelationType":null,"assessmentConclusion":"UNDETERMINED",
                "reasonCodes":[],"confidence":0.2,"mechanismChain":[],"evidenceLinks":[],
                "alternativeCauses":[],"assumptions":[],"uncertaintyCodes":["MECHANISM_SPECULATIVE"],
                "uncertainties":["%s"],"rationale":"Scripted assessment deferred."}
                """.formatted(candidateRef, reason);
    }

    private String expectedDecision(JsonNode payload, String sourceRef, String targetRef) {
        return pairExpectedDecision(expectedPair(payload, sourceRef, targetRef));
    }

    private static String pairExpectedDecision(JsonNode pair) {
        if (pair == null) return "DEFER";
        var expected = pair.path("expectedDecision").asString("DEFER");
        return "NOT_ACCEPT".equals(expected)
                        && "REVIEW".equals(pair.path("minimumStage").asString())
                ? "REVIEW_REJECT"
                : expected;
    }

    private JsonNode expectedPair(JsonNode payload, String sourceRef, String targetRef) {
        var sourceArticles = articlesForRef(payload.path("evidence"), sourceRef);
        var targetArticles = articlesForRef(payload.path("evidence"), targetRef);
        var sourceStatements = statementsForRef(payload.path("evidence"), sourceRef);
        var targetStatements = statementsForRef(payload.path("evidence"), targetRef);
        for (var pair : slice.path("pairs")) {
            if (sourceArticles.contains(pair.path("cause").asString())
                    && targetArticles.contains(pair.path("effect").asString())
                    && catalogTypeAllowed(payload.path("events"), sourceRef, pair.path("causeTypes"))
                    && catalogTypeAllowed(payload.path("events"), targetRef, pair.path("effectTypes"))
                    && statementAllowed(sourceStatements, pair.path("causeEquivalentStatements"))
                    && statementAllowed(targetStatements, pair.path("effectEquivalentStatements"))) {
                return pair;
            }
        }
        return null;
    }

    private Set<String> articlesForRef(JsonNode evidence, String eventRef) {
        var result = new LinkedHashSet<String>();
        for (var item : evidence) {
            if (!eventRef.equals(item.path("eventRef").asString())) continue;
            var article = articleForStatement(item.path("statement").asString());
            if (article != null) result.add(article);
        }
        return result;
    }

    private static Set<String> statementsForRef(JsonNode evidence, String eventRef) {
        var result = new LinkedHashSet<String>();
        for (var item : evidence) {
            if (eventRef.equals(item.path("eventRef").asString()))
                result.add(item.path("statement").asString());
        }
        return Set.copyOf(result);
    }

    private static String firstEvidenceRef(JsonNode evidence, String sourceRef, String targetRef) {
        for (var item : evidence) {
            var eventRef = item.path("eventRef").asString();
            if (sourceRef.equals(eventRef) || targetRef.equals(eventRef))
                return item.path("ref").asString();
        }
        return null;
    }

    private static String firstEvidenceRefForEvent(JsonNode evidence, String eventRef) {
        for (var item : evidence) {
            if (eventRef.equals(item.path("eventRef").asString()))
                return item.path("ref").asString();
        }
        return null;
    }

    private String adjudication(String user) {
        var payload = json.readTree(objectJson(user));
        var evidence = firstEvidenceId(payload);
        if (evidence == null) {
            throw new IllegalStateException("review prompt has no evidenceId");
        }
        var expected = expectedDecision(payload);
        if ("ACCEPT".equals(expected)) {
            return """
                    {"outcome":"LLM_ACCEPT","relationType":"CONTRIBUTES_TO","evidenceLevel":"SUPPORTED",
                    "direction":"FORWARD","directionEvidenceIds":["%s"],"caseEvidenceIds":["%s"],
                    "counterEvidenceIds":[],"mechanismSteps":[{"description":"Fixture evidence supports the directed pair.",
                    "supportBasis":"CASE_EVIDENCE","evidenceIds":["%s"]}],"alternatives":[],
                    "temporalAssessment":"COMPATIBLE","temporalEvidenceIds":["%s"],"confidence":0.9,
                    "reasonCodes":["SCRIPTED_FIXTURE_ACCEPT"],"rationale":"Deterministic fixture oracle accepts this pair."}
                    """.formatted(evidence, evidence, evidence, evidence);
        }
        if ("NOT_ACCEPT".equals(expected)) {
            return """
                    {"outcome":"LLM_REJECT","relationType":null,"evidenceLevel":"HYPOTHESIZED",
                    "direction":"UNRESOLVED","directionEvidenceIds":["%s"],"caseEvidenceIds":["%s"],
                    "counterEvidenceIds":[],"mechanismSteps":[],"alternatives":[],
                    "temporalAssessment":"UNRESOLVED","temporalEvidenceIds":[],"confidence":0.9,
                    "reasonCodes":["SCRIPTED_FIXTURE_REJECT"],"rationale":"Deterministic fixture oracle rejects this pair."}
                    """.formatted(evidence, evidence);
        }
        return """
                {"outcome":"LLM_UNRESOLVED","relationType":null,"evidenceLevel":"HYPOTHESIZED",
                "direction":"UNRESOLVED","directionEvidenceIds":["%s"],"caseEvidenceIds":["%s"],
                "counterEvidenceIds":[],"mechanismSteps":[],"alternatives":[],
                "temporalAssessment":"UNRESOLVED","temporalEvidenceIds":[],
                "confidence":0.2,"reasonCodes":["INSUFFICIENT_EVIDENCE"],
                "rationale":"Scripted review keeps the pair unresolved and inactive."}
                """.formatted(evidence, evidence);
    }

    /** Fixture oracle: identify the directed pair from event-bound evidence, never from runtime UUID constants. */
    private String expectedDecision(JsonNode payload) {
        if (payload.has("dossier")) return expectedOpenDecision(payload.path("dossier"));
        var analysis = payload.path("analysis");
        var source = analysis.path("sourceEventId").asString();
        var target = analysis.path("targetEventId").asString();
        if (source.isBlank() || target.isBlank()) return "DEFER";
        var sourceArticles = articlesForEvent(analysis.path("evidenceCatalog"), source);
        var targetArticles = articlesForEvent(analysis.path("evidenceCatalog"), target);
        var sourceStatements = statementsForEvent(analysis.path("evidenceCatalog"), source);
        var targetStatements = statementsForEvent(analysis.path("evidenceCatalog"), target);
        for (var pair : slice.path("pairs")) {
            if (sourceArticles.contains(pair.path("cause").asString())
                    && targetArticles.contains(pair.path("effect").asString())
                    && eventTypeAllowed(source, pair.path("causeTypes"))
                    && eventTypeAllowed(target, pair.path("effectTypes"))
                    && statementAllowed(sourceStatements, pair.path("causeEquivalentStatements"))
                    && statementAllowed(targetStatements, pair.path("effectEquivalentStatements"))) {
                mechanismDiagnostics.add(Map.of(
                        "stage",
                        "legacy-review",
                        "reason",
                        "MATCHED_GOLD_PAIR:" + pair.path("id").asString() + ":"
                                + pair.path("expectedDecision").asString("DEFER"),
                        "sourceEvent",
                        source,
                        "targetEvent",
                        target,
                        "sourceArticles",
                        List.copyOf(sourceArticles),
                        "targetArticles",
                        List.copyOf(targetArticles),
                        "sourceStatements",
                        List.copyOf(sourceStatements),
                        "targetStatements",
                        List.copyOf(targetStatements)));
                return pair.path("expectedDecision").asString("DEFER");
            }
        }
        return "DEFER";
    }

    /** Open hypotheses carry endpoint-bound evidence instead of the legacy event-bound catalog. */
    private String expectedOpenDecision(JsonNode dossier) {
        var hypothesis = dossier.path("hypothesis");
        var source = hypothesis.path("source");
        var target = hypothesis.path("target");
        var sourceEvent = source.path("eventId").asString();
        var targetEvent = target.path("eventId").asString();
        var sourceEndpoint = source.path("endpointId").asString();
        var targetEndpoint = target.path("endpointId").asString();
        if (sourceEvent.isBlank() || targetEvent.isBlank() || sourceEndpoint.isBlank() || targetEndpoint.isBlank()) {
            recordOpenReviewDiagnostic(
                    "UNBOUND_DOSSIER",
                    sourceEvent,
                    targetEvent,
                    sourceEndpoint,
                    targetEndpoint,
                    Set.of(),
                    Set.of(),
                    dossier.path("evidenceCatalog"));
            return "DEFER";
        }
        var evidence = dossier.path("evidenceCatalog");
        var sourceArticles = articlesForEndpoint(evidence, sourceEndpoint);
        var targetArticles = articlesForEndpoint(evidence, targetEndpoint);
        var sourceStatements = Set.of(source.path("statement").asString());
        var targetStatements = Set.of(target.path("statement").asString());
        if (!hasRelationClaim(evidence, sourceEndpoint, targetEndpoint)) {
            recordOpenReviewDiagnostic(
                    "NO_BOUND_RELATION_CLAIM",
                    sourceEvent,
                    targetEvent,
                    sourceEndpoint,
                    targetEndpoint,
                    sourceArticles,
                    targetArticles,
                    evidence);
            return "DEFER";
        }
        for (var pair : slice.path("pairs")) {
            var fixtureArticlesMatch =
                    sourceArticles.contains(pair.path("cause").asString())
                            && targetArticles.contains(pair.path("effect").asString());
            var endpointStatementsMatch = pair.path("causeEquivalentStatements").isArray()
                    && !pair.path("causeEquivalentStatements").isEmpty()
                    && pair.path("effectEquivalentStatements").isArray()
                    && !pair.path("effectEquivalentStatements").isEmpty()
                    && statementAllowed(sourceStatements, pair.path("causeEquivalentStatements"))
                    && statementAllowed(targetStatements, pair.path("effectEquivalentStatements"));
            if ((fixtureArticlesMatch || endpointStatementsMatch)
                    && endpointTypeAllowed(source, sourceEvent, pair.path("causeTypes"))
                    && endpointTypeAllowed(target, targetEvent, pair.path("effectTypes"))) {
                recordOpenReviewDiagnostic(
                        "MATCHED_GOLD_PAIR:" + pair.path("id").asString() + ":"
                                + pair.path("expectedDecision").asString("DEFER"),
                        sourceEvent,
                        targetEvent,
                        sourceEndpoint,
                        targetEndpoint,
                        sourceArticles,
                        targetArticles,
                        evidence);
                return pair.path("expectedDecision").asString("DEFER");
            }
        }
        recordOpenReviewDiagnostic(
                "NO_GOLD_PAIR",
                sourceEvent,
                targetEvent,
                sourceEndpoint,
                targetEndpoint,
                sourceArticles,
                targetArticles,
                evidence);
        return "DEFER";
    }

    private void recordOpenReviewDiagnostic(
            String reason,
            String sourceEvent,
            String targetEvent,
            String sourceEndpoint,
            String targetEndpoint,
            Set<String> sourceArticles,
            Set<String> targetArticles,
            JsonNode evidence) {
        var diagnostic = new LinkedHashMap<String, Object>();
        diagnostic.put("stage", "open-review");
        diagnostic.put("reason", reason);
        diagnostic.put("sourceEvent", sourceEvent);
        diagnostic.put("targetEvent", targetEvent);
        diagnostic.put("sourceEndpoint", sourceEndpoint);
        diagnostic.put("targetEndpoint", targetEndpoint);
        diagnostic.put("sourceType", fixtureEventTypeById.getOrDefault(sourceEvent, "MISSING"));
        diagnostic.put("targetType", fixtureEventTypeById.getOrDefault(targetEvent, "MISSING"));
        diagnostic.put("sourceArticles", List.copyOf(sourceArticles));
        diagnostic.put("targetArticles", List.copyOf(targetArticles));
        diagnostic.put("evidence", evidence.toString());
        mechanismDiagnostics.add(Map.copyOf(diagnostic));
    }

    private static boolean hasRelationClaim(JsonNode evidenceCatalog, String sourceEndpoint, String targetEndpoint) {
        for (var evidence : evidenceCatalog) {
            if ("RELATION_CLAIM".equals(evidence.path("kind").asString())
                    && sourceEndpoint.equals(evidence.path("causeEndpointId").asString())
                    && targetEndpoint.equals(evidence.path("effectEndpointId").asString())) return true;
        }
        return false;
    }

    private static Set<String> statementsForEvent(JsonNode evidenceCatalog, String eventId) {
        var result = new LinkedHashSet<String>();
        for (var evidence : evidenceCatalog) {
            if (eventId.equals(evidence.path("eventId").asString())) {
                result.add(evidence.path("statement").asString());
            }
        }
        return Set.copyOf(result);
    }

    private static boolean statementAllowed(Set<String> actualStatements, JsonNode expectedStatements) {
        if (!expectedStatements.isArray() || expectedStatements.isEmpty()) return true;
        var article = new UUID(0, 0);
        var fingerprint = "0".repeat(64);
        for (var expected : expectedStatements) {
            var gold = new CausalBenchmarkEndpointMatcher.Gold(article, Set.of(), List.of(expected.asString()));
            for (var actual : actualStatements) {
                var observed = new CausalBenchmarkEndpointMatcher.Observed(
                        "fixture", article, null, null, actual, fingerprint);
                if (CausalBenchmarkEndpointMatcher.match(gold, observed).matched()) return true;
            }
        }
        return false;
    }

    private Set<String> articlesForEvent(JsonNode evidenceCatalog, String eventId) {
        var result = new LinkedHashSet<String>();
        for (var evidence : evidenceCatalog) {
            if (!eventId.equals(evidence.path("eventId").asString())) continue;
            var article =
                    fixtureArticleByRuntimeId.get(evidence.path("articleId").asString());
            if (article == null)
                article = articleForStatement(evidence.path("statement").asString());
            if (article != null) result.add(article);
        }
        return result;
    }

    private Set<String> articlesForEndpoint(JsonNode evidenceCatalog, String endpointId) {
        var result = new LinkedHashSet<String>();
        for (var evidence : evidenceCatalog) {
            if (!endpointId.equals(evidence.path("endpointId").asString())) continue;
            var article =
                    fixtureArticleByRuntimeId.get(evidence.path("articleId").asString());
            if (article == null)
                article = articleForStatement(evidence.path("statement").asString());
            if (article != null) result.add(article);
        }
        return result;
    }

    private boolean endpointTypeAllowed(JsonNode endpoint, String eventId, JsonNode allowed) {
        var registered = fixtureEventTypeById.get(eventId);
        if (registered != null) return contains(allowed, registered);
        var canonical = endpoint.path("canonicalType").asString();
        if (!canonical.isBlank() && contains(allowed, canonical)) return true;
        var raw = endpoint.path("rawPredicate").asString();
        for (var part : raw.split("\\s*\\|\\s*")) {
            var normalized = part.strip();
            if (normalized.startsWith("UNSEEN_SCRIPTED_")) {
                normalized = normalized.substring("UNSEEN_SCRIPTED_".length());
            }
            if (contains(allowed, normalized)) return true;
        }
        return false;
    }

    private boolean eventTypeAllowed(String eventId, JsonNode allowed) {
        var actual = fixtureEventTypeById.get(eventId);
        return actual != null && contains(allowed, actual);
    }

    private static boolean catalogTypeAllowed(JsonNode events, String eventRef, JsonNode allowed) {
        for (var event : events) {
            if (eventRef.equals(event.path("ref").asString())) {
                return contains(allowed, event.path("type").asString());
            }
        }
        return false;
    }

    private String articleForStatement(String statement) {
        for (var article : slice.path("articles")) {
            for (var mention : article.path("expectedMentions")) {
                if (statement.equals(mention.path("statement").asString())) {
                    return article.path("id").asString();
                }
            }
        }
        return null;
    }

    private static String objectJson(String user) {
        var start = user.indexOf('{');
        var end = user.lastIndexOf('}');
        if (start < 0 || end < start) return "{}";
        return user.substring(start, end + 1);
    }

    private static String firstEvidenceId(JsonNode node) {
        if (node.isObject() && node.hasNonNull("evidenceId"))
            return node.get("evidenceId").asString();
        for (var child : node) {
            var found = firstEvidenceId(child);
            if (found != null) return found;
        }
        return null;
    }

    private static Map<String, Object> mention(
            String key, String type, String statement, List<Map<String, Object>> arguments, String segmentId) {
        return mention(key, type, statement, arguments, segmentId, unknownTime());
    }

    private static Map<String, Object> mention(
            String key,
            String type,
            String statement,
            List<Map<String, Object>> arguments,
            String segmentId,
            Map<String, Object> time) {
        var mention = new LinkedHashMap<String, Object>();
        mention.put("key", key);
        mention.put("rawTypeLabel", "UNSEEN_SCRIPTED_" + type);
        mention.put("canonicalType", type);
        mention.put("statement", statement);
        mention.put("modality", "OCCURRED");
        mention.put("arguments", arguments);
        mention.put("time", time);
        var evidence = new LinkedHashSet<String>();
        evidence.add(segmentId);
        for (var argument : arguments) evidence.add(String.valueOf(argument.get("segmentId")));
        if (time.get("segmentId") instanceof String timeSegment && !timeSegment.isBlank()) evidence.add(timeSegment);
        mention.put(
                "evidence", evidence.stream().map(id -> Map.of("segmentId", id)).toList());
        return mention;
    }

    private static Map<String, Object> unknownTime() {
        var time = new LinkedHashMap<String, Object>();
        time.put("expression", null);
        time.put("start", null);
        time.put("end", null);
        time.put("kind", "UNKNOWN");
        time.put("granularity", "UNKNOWN");
        time.put("segmentId", null);
        return time;
    }

    private static Map<String, Object> mentionedTime(JsonNode payload) {
        for (var segment : payload.path("untrustedArticle").path("segments")) {
            var matcher = ARTICLE_DATE.matcher(segment.path("text").asString());
            if (!matcher.find()) continue;
            var expression = matcher.group();
            var time = new LinkedHashMap<String, Object>();
            time.put("expression", expression);
            time.put("start", LocalDate.parse(expression, ARTICLE_DATE_FORMAT).toString());
            time.put("end", null);
            time.put("kind", "EXACT");
            time.put("granularity", "DAY");
            time.put("segmentId", segment.path("id").asString());
            return time;
        }
        return unknownTime();
    }

    private List<Map<String, Object>> arguments(
            JsonNode article, String type, String statement, String segment, JsonNode payload, boolean restatedCause) {
        var opening = opening(payload);
        if ("REGULATORY_DECISION".equals(type)) {
            var subject = regulatorySubject(article, statement);
            var subjectArgument = argument("SUBJECT", subject, segmentId(payload, subject));
            if (restatedCause) return List.of(subjectArgument);
            return List.of(argument("AUTHORITY", opening.text(), opening.segmentId()), subjectArgument);
        }
        return switch (type) {
            case "MARKET_MOVEMENT", "PRODUCTION_CHANGE", "FUND_FLOW" -> List.of(argument("ASSET", statement, segment));
            case "FACILITY_CLOSURE", "FACILITY_OPENING", "ACCIDENT" ->
                List.of(argument("FACILITY", statement, segment));
            case "LAW_POLICY_CHANGE", "REGULATORY_INVESTIGATION" ->
                List.of(
                        argument("AUTHORITY", opening.text(), opening.segmentId()),
                        argument("SUBJECT", statement, segment));
            case "NATURAL_DISASTER", "EXTREME_WEATHER" -> List.of(argument("LOCATION", statement, segment));
            case "CYBER_ATTACK" -> List.of(argument("TARGET", statement, segment));
            case "SERVICE_OUTAGE" -> List.of(argument("SERVICE", statement, segment));
            case "INFRASTRUCTURE_FAILURE", "FIRE" -> List.of(argument("FACILITY", statement, segment));
            case "ANALYST_ACTION" ->
                List.of(
                        argument("ORGANIZATION", opening.text(), opening.segmentId()),
                        argument("ASSET", statement, segment));
            case "TECHNOLOGY_INTEGRATION" ->
                List.of(
                        argument("ORGANIZATION", opening.text(), opening.segmentId()),
                        argument("PRODUCT", statement, segment));
            default -> throw new IllegalStateException("no scripted roles for " + type);
        };
    }

    private String regulatorySubject(JsonNode article, String statement) {
        var parsed = approvedSubject(statement);
        if (parsed != null) return parsed;
        var articleId = article.path("id").asString();
        for (var pair : slice.path("pairs")) {
            if (!articleId.equals(pair.path("effect").asString())) continue;
            var sourceId = pair.path("cause").asString();
            for (var source : slice.path("articles")) {
                if (!sourceId.equals(source.path("id").asString())) continue;
                for (var expected : source.path("expectedMentions")) {
                    if (!"REGULATORY_DECISION".equals(expected.path("type").asString())) continue;
                    var sourceSubject =
                            approvedSubject(expected.path("statement").asString());
                    if (sourceSubject != null) return sourceSubject;
                }
            }
        }
        return statement;
    }

    private static String approvedSubject(String statement) {
        var lower = statement.toLowerCase(Locale.ROOT);
        var marker = lower.indexOf("approved ");
        if (marker < 0) return null;
        var value = statement.substring(marker + "approved ".length()).strip();
        var end = value.toLowerCase(Locale.ROOT).indexOf(" for ");
        if (end >= 0) value = value.substring(0, end).strip();
        return value.isBlank() ? null : value;
    }

    private static Map<String, Object> argument(String role, String value, String segmentId) {
        return Map.of(
                "rawRoleLabel", "UNSEEN_SCRIPTED_" + role,
                "canonicalRole", role,
                "value", value,
                "segmentId", segmentId);
    }

    private static String segmentId(JsonNode payload, String value) {
        for (var segment : payload.path("untrustedArticle").path("segments")) {
            if (segment.path("text").asString().contains(value))
                return segment.path("id").asString();
        }
        throw new IllegalStateException("segment does not contain: " + value);
    }

    private static Span opening(JsonNode payload) {
        var segment = payload.path("untrustedArticle").path("segments").get(0);
        var words = segment.path("text").asString().split(" ");
        var count = Math.min(3, words.length);
        return new Span(segment.path("id").asString(), String.join(" ", Arrays.copyOf(words, count)));
    }

    /** Uses the complete source-grounded causal clause rather than an unrelated article opening. */
    private static Span causalEvidence(JsonNode payload, String causeStatement) {
        for (var segment : payload.path("untrustedArticle").path("segments")) {
            var text = segment.path("text").asString();
            if (causeStatement != null && text.contains(causeStatement)) {
                return new Span(segment.path("id").asString(), text);
            }
        }
        return opening(payload);
    }

    private record Span(String segmentId, String text) {}

    static final class Embeddings implements EmbeddingModel {
        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            var results = new ArrayList<Embedding>();
            for (var index = 0; index < request.getInstructions().size(); index++) {
                results.add(new Embedding(vector(request.getInstructions().get(index)), index));
            }
            return new EmbeddingResponse(results);
        }

        @Override
        public float[] embed(Document document) {
            return vector(document.getText());
        }

        @Override
        public int dimensions() {
            return 64;
        }
    }

    /**
     * Stable semantic identities for the grounded cross-article restatements used by the frozen corpus.
     * Unrelated fixture statements get their own deterministic bucket; the larger dimension keeps accidental
     * collisions from turning a scripted benchmark into an identity oracle.
     */
    static float[] vector(String text) {
        var lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
        int index;
        if (lower.contains("cut crude production")
                || lower.contains("cut cobalt production")
                || lower.contains("production cut")
                || lower.contains("saudi cut")
                || lower.contains("norland cut")) {
            index = 0;
        } else if (lower.contains("brent crude rose")
                || lower.contains("brent rose")
                || lower.contains("cobalt futures advanced")
                || lower.contains("jump in oil prices")
                || lower.contains("rise in oil prices")
                || lower.contains("jump in cobalt prices")
                || lower.contains("rise in cobalt prices")) {
            index = 1;
        } else if (lower.contains("tightened export rules")
                || lower.contains("new us export rules")
                || lower.contains("tighter chip export rules")) {
            index = 2;
        } else if (lower.contains("closed the north berth")
                || lower.contains("closed the north processing line")
                || lower.contains("berth closure")
                || lower.contains("processing line closure")
                || lower.contains("port closure")
                || lower.contains("refinery closure")) {
            index = 3;
        } else if (lower.contains("wheat prices fell") || lower.contains("lithium carbonate prices declined")) {
            index = 4;
        } else if (lower.contains("bitcoin") || lower.contains("carbon credits")) {
            index = 5;
        } else if (lower.contains("nvidia shares fell") || lower.contains("aster compute shares declined")) {
            index = 6;
        } else if (lower.contains("closed the copper ridge mine") || lower.contains("copper ridge closure")) {
            index = 55;
        } else if (lower.contains("approved neurava") || lower.contains("regulatory approval")) {
            index = 56;
        } else {
            index = 7 + Math.floorMod(lower.hashCode(), 57);
        }
        var vector = new float[64];
        vector[index] = 1f;
        return vector;
    }
}
