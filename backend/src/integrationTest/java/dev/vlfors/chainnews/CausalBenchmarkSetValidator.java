package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import tools.jackson.databind.JsonNode;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZoneOffset;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Consistency checks for the synthetic causal benchmark set, run before any paid call.
 *
 * <p>Every article's first full date ("Tuesday, October 6, 2026") is its event date. Checks: unique IDs,
 * pairs reference existing articles, weekday matches the date, event not after publication, and for
 * {@code CAUSAL} pairs: cause not after effect, and the effect's relative restatement ("a day earlier",
 * "on Friday") points to the cause's date.</p>
 */
final class CausalBenchmarkSetValidator {

    record Problem(String code, String where, String detail) {}

    private static final String WEEKDAYS = "Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday";
    private static final Pattern FULL_DATE = Pattern.compile("\\b(" + WEEKDAYS + "), ("
            + "January|February|March|April|May|June|July|August|September|October|November|December"
            + ") (\\d{1,2}), (\\d{4})");
    private static final Pattern BARE_WEEKDAY = Pattern.compile("\\bon (" + WEEKDAYS + ")\\b(?!,)");
    private static final Pattern DAY_BEFORE = Pattern.compile("a day earlier|the day before|the previous day");

    private CausalBenchmarkSetValidator() {}

    static List<Problem> validate(JsonNode set) {
        if (!CausalBenchmarkFixtures.VERSION.equals(set.path("version").asString())) {
            return List.of(new Problem("UNSUPPORTED_VERSION", "set", "expected " + CausalBenchmarkFixtures.VERSION));
        }
        var problems = new ArrayList<Problem>();
        var articles = new HashMap<String, JsonNode>();
        var eventDates = new HashMap<String, LocalDate>();
        for (var article : set.path("articles")) {
            var id = article.path("id").asString();
            if (articles.put(id, article) != null) {
                problems.add(new Problem("DUPLICATE_ID", id, "article id repeated"));
            }
            var content = article.path("content").asString();
            var matcher = FULL_DATE.matcher(content);
            LocalDate first = null;
            while (matcher.find()) {
                var date = date(matcher);
                var written = matcher.group(1);
                var actual = date.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
                if (!written.equals(actual)) {
                    problems.add(new Problem("WEEKDAY_MISMATCH", id, matcher.group() + " is a " + actual));
                }
                if (first == null) {
                    first = date;
                }
            }
            if (first == null) {
                problems.add(new Problem("NO_EVENT_DATE", id, "no full date in content"));
                continue;
            }
            eventDates.put(id, first);
            var published = Instant.parse(article.path("publishedAt").asString())
                    .atZone(ZoneOffset.UTC)
                    .toLocalDate();
            if (first.isAfter(published)) {
                problems.add(new Problem("EVENT_AFTER_PUBLICATION", id, first + " after " + published));
            }
        }
        var pairIds = new HashSet<String>();
        for (var pair : set.path("pairs")) {
            var id = pair.path("id").asString();
            if (!pairIds.add(id)) {
                problems.add(new Problem("DUPLICATE_ID", id, "pair id repeated"));
            }
            var cause = pair.path("cause").asString();
            var effect = pair.path("effect").asString();
            if (!articles.containsKey(cause) || !articles.containsKey(effect)) {
                problems.add(new Problem("UNKNOWN_ARTICLE", id, cause + " -> " + effect));
                continue;
            }
            var label = pair.path("label").asString();
            checkV6Pair(pair, articles, problems);
            if ((!"CAUSAL".equals(label) && !"REPORTED".equals(label) && !"SUPPORTED".equals(label))
                    || cause.equals(effect)) {
                continue;
            }
            checkCausalOrder(id, articles.get(cause), articles.get(effect), eventDates, problems);
        }
        checkArticles(articles, problems);
        checkIncidentalRelations(set, articles, problems);
        checkV6Set(set, articles, problems);
        if (set.path("diagnosticProfile").isObject()) {
            checkDiagnosticProfile(set, problems);
        }
        return problems;
    }

    private static void checkDiagnosticProfile(JsonNode set, List<Problem> problems) {
        var profile = set.path("diagnosticProfile");
        if (!CausalBenchmarkSlice.IMPLICIT_DIAGNOSTIC_VARIANT.equals(profile.path("version").asString())) {
            problems.add(new Problem("DIAGNOSTIC_PROFILE", "set", "unsupported profile version"));
            return;
        }
        if (profile.path("articles").asInt() != set.path("articles").size()
                || profile.path("pairs").asInt() != set.path("pairs").size()
                || set.path("articles").size() != 19
                || set.path("pairs").size() != 10) {
            problems.add(new Problem(
                    "DIAGNOSTIC_PROFILE",
                    "set",
                    "implicit diagnostic must preserve all 19 articles and 10 scored pairs"));
        }
        if (profile.path("maximumSelectedPairsPerTarget").asInt() != 100
                || profile.path("requiredImplicitPositivePairs").asInt() != 4
                || profile.path("requiredHardNegativePairs").asInt() != 2
                || Double.compare(profile.path("minimumOverallStrictAccuracy").asDouble(), 0.8) != 0
                || Double.compare(profile.path("minimumFinalDecisionCompletion").asDouble(), 0.8) != 0
                || Double.compare(profile.path("minimumImplicitPositiveRecall").asDouble(), 1.0) != 0) {
            problems.add(new Problem("DIAGNOSTIC_PROFILE", "set", "implicit diagnostic owner thresholds were changed"));
        }
    }

    private static final Set<String> LABELS = Set.of(
            "REPORTED",
            "SUPPORTED",
            "HYPOTHESIZED",
            "NONE",
            "REVERSED",
            "COMMON_CAUSE",
            "WRONG_BINDING",
            "UNKNOWN_TIME");

    private static void checkLabelAndDecision(JsonNode pair, List<Problem> problems) {
        var id = pair.path("id").asString();
        var label = pair.path("label").asString();
        if (!LABELS.contains(label)) {
            problems.add(new Problem("LABEL", id, label));
        }
        var edge = pair.path("edge").asString();
        if (!"DIRECT".equals(edge) && !"PATH".equals(edge)) {
            problems.add(new Problem("EDGE", id, edge));
        }
        if (pair.path("fixture").asString().isBlank()) {
            problems.add(new Problem("FIXTURE", id, "fixture is required"));
        }
        var legacy = pair.path("legacyLabel").asString();
        if (!"CAUSAL".equals(legacy) && !"NONE".equals(legacy)) {
            problems.add(new Problem("LEGACY_LABEL", id, legacy));
        }
        var decision = pair.path("expectedDecision").asString();
        if (!"ACCEPT".equals(decision) && !"DEFER".equals(decision) && !"NOT_ACCEPT".equals(decision)) {
            problems.add(new Problem("EXPECTED_DECISION", id, decision));
        }
    }

    private static final Set<String> STAGES = Set.of("EXTRACTION", "CANDIDATE", "REVIEW", "ACTIVE_RELATION", "PATH");

    private static void checkArticles(Map<String, JsonNode> articles, List<Problem> problems) {
        var supported = new HashSet<String>();
        for (var type : EventType.values()) supported.add(type.name());
        for (var article : articles.values()) {
            var id = article.path("id").asString();
            var mentions = article.path("expectedMentions");
            if (!mentions.isArray() || mentions.isEmpty()) {
                problems.add(new Problem("EXPECTED_MENTIONS", id, "expected mentions are required"));
                continue;
            }
            var content = article.path("content").asString();
            for (var mention : mentions) {
                var type = mention.path("type").asString();
                if (!supported.contains(type)) {
                    problems.add(new Problem("UNSUPPORTED_TYPE", id, type));
                }
                var statement = mention.path("statement").asString();
                if (statement.isBlank() || !content.contains(statement)) {
                    problems.add(new Problem("EXPECTED_MENTION_ABSENT", id, statement));
                }
            }
        }
    }

    private static void checkEndpoints(JsonNode pair, Map<String, JsonNode> articles, List<Problem> problems) {
        checkLabelAndDecision(pair, problems);
        var id = pair.path("id").asString();
        var stage = pair.path("minimumStage").asString();
        if (!STAGES.contains(stage)) {
            problems.add(new Problem("MINIMUM_STAGE", id, stage));
        }
        var edge = pair.path("edge").asString();
        if ("PATH".equals(edge) && !"PATH".equals(stage)) {
            problems.add(new Problem("MINIMUM_STAGE", id, "a path pair must declare minimum stage PATH"));
        }
        if ("DIRECT".equals(edge) && "PATH".equals(stage)) {
            problems.add(new Problem("MINIMUM_STAGE", id, "a direct pair cannot declare minimum stage PATH"));
        }
        requireEndpointTypes(pair, "cause", "causeTypes", articles, problems);
        requireEndpointTypes(pair, "effect", "effectTypes", articles, problems);
        if ("REPORTED".equals(pair.path("label").asString())
                || "SUPPORTED".equals(pair.path("label").asString())) {
            requireEquivalentStatements(pair, "causeEquivalentStatements", articles, problems);
            requireEquivalentStatements(pair, "effectEquivalentStatements", articles, problems);
        }
    }

    private static final Set<String> V6_INFERENCE_MODES =
            Set.of("IMPLICIT_MECHANISM", "EXPLICIT_CONTROL", "UNCERTAIN_ALTERNATIVES", "HARD_NEGATIVE");

    private static void checkV6Pair(JsonNode pair, Map<String, JsonNode> articles, List<Problem> problems) {
        checkEndpoints(pair, articles, problems);
        var id = pair.path("id").asString();
        var mode = pair.path("inferenceMode").asString();
        if (!V6_INFERENCE_MODES.contains(mode)) {
            problems.add(new Problem("INFERENCE_MODE", id, mode));
            return;
        }
        if (!pair.has("explicitEndToEndClaim")
                || !pair.path("explicitEndToEndClaim").isBoolean()) {
            problems.add(new Problem("INFERENCE_CONTRACT", id, "explicitEndToEndClaim boolean is required"));
            return;
        }
        var decision = pair.path("expectedDecision").asString();
        var explicitClaim = pair.path("explicitEndToEndClaim").asBoolean();
        switch (mode) {
            case "IMPLICIT_MECHANISM" -> {
                if (explicitClaim
                        || !"ACCEPT".equals(decision)
                        || !"SUPPORTED".equals(pair.path("label").asString())
                        || !"PATH".equals(pair.path("edge").asString())) {
                    problems.add(new Problem(
                            "IMPLICIT_POSITIVE_CONTRACT",
                            id,
                            "implicit positives must be claim-free SUPPORTED PATH accepts"));
                }
                checkNoCoGroundedEndpoints(pair, articles, problems);
                checkMechanismEvidence(pair, articles, problems);
            }
            case "EXPLICIT_CONTROL" -> {
                if (!explicitClaim
                        || !"ACCEPT".equals(decision)
                        || !"DIRECT".equals(pair.path("edge").asString())
                        || !("REPORTED".equals(pair.path("label").asString())
                                || "SUPPORTED".equals(pair.path("label").asString()))) {
                    problems.add(new Problem(
                            "EXPLICIT_CONTROL_CONTRACT",
                            id,
                            "explicit controls must be direct accepts with a declared claim"));
                }
            }
            case "UNCERTAIN_ALTERNATIVES" -> {
                if (explicitClaim
                        || !"DEFER".equals(decision)
                        || !"HYPOTHESIZED".equals(pair.path("label").asString())) {
                    problems.add(new Problem(
                            "UNCERTAIN_CONTRACT", id, "uncertain alternatives must be claim-free deferrals"));
                }
            }
            case "HARD_NEGATIVE" -> {
                if (explicitClaim
                        || !"NOT_ACCEPT".equals(decision)
                        || !("REVERSED".equals(pair.path("label").asString())
                                || "COMMON_CAUSE".equals(pair.path("label").asString())
                                || "NONE".equals(pair.path("label").asString())
                                || "WRONG_BINDING".equals(pair.path("label").asString()))) {
                    problems.add(
                            new Problem("HARD_NEGATIVE_CONTRACT", id, "hard negatives must be claim-free non-accepts"));
                }
            }
            default -> throw new IllegalStateException("validated inference mode is not handled: " + mode);
        }
    }

    private static void checkNoCoGroundedEndpoints(
            JsonNode pair, Map<String, JsonNode> articles, List<Problem> problems) {
        for (var article : articles.values()) {
            var content = article.path("content").asString();
            var hasCause = false;
            for (var statement : pair.path("causeEquivalentStatements")) {
                hasCause |= content.contains(statement.asString());
            }
            var hasEffect = false;
            for (var statement : pair.path("effectEquivalentStatements")) {
                hasEffect |= content.contains(statement.asString());
            }
            if (hasCause && hasEffect) {
                problems.add(new Problem(
                        "IMPLICIT_END_TO_END_GROUNDING",
                        pair.path("id").asString(),
                        "both endpoints are already grounded in "
                                + article.path("id").asString()));
            }
        }
    }

    private static void checkMechanismEvidence(JsonNode pair, Map<String, JsonNode> articles, List<Problem> problems) {
        var id = pair.path("id").asString();
        var evidence = pair.path("mechanismEvidence");
        if (!evidence.isArray() || evidence.size() < 3) {
            problems.add(new Problem(
                    "MECHANISM_EVIDENCE", id, "an implicit positive needs at least three grounded mechanism facts"));
            return;
        }
        var evidenceArticles = new HashSet<String>();
        for (var fact : evidence) {
            var articleId = fact.path("article").asString();
            var article = articles.get(articleId);
            var statement = fact.path("statement").asString();
            if (article == null || statement.isBlank() || !contains(article, statement)) {
                problems.add(new Problem("MECHANISM_EVIDENCE", id, articleId + " does not ground: " + statement));
            } else {
                evidenceArticles.add(articleId);
            }
        }
        var cause = pair.path("cause").asString();
        var effect = pair.path("effect").asString();
        if (evidenceArticles.size() < 3
                || !evidenceArticles.contains(cause)
                || !evidenceArticles.contains(effect)
                || evidenceArticles.stream().noneMatch(article -> !cause.equals(article) && !effect.equals(article))) {
            problems.add(new Problem(
                    "MECHANISM_EVIDENCE",
                    id,
                    "an implicit positive must join cause, intermediate and effect articles"));
        }
    }

    private static void checkV6Set(JsonNode set, Map<String, JsonNode> articles, List<Problem> problems) {
        if (!set.path("labelsFrozen").asBoolean()) {
            problems.add(new Problem("LABELS_NOT_FROZEN", "set", "v6 labels must be frozen before execution"));
        }
        var modes = new HashMap<String, Integer>();
        var decisions = new HashMap<String, Integer>();
        var implicitPositiveIds = new HashSet<String>();
        var hardNegativeIds = new HashSet<String>();
        for (var pair : set.path("pairs")) {
            var mode = pair.path("inferenceMode").asString();
            modes.merge(mode, 1, Integer::sum);
            decisions.merge(pair.path("expectedDecision").asString(), 1, Integer::sum);
            if ("IMPLICIT_MECHANISM".equals(mode))
                implicitPositiveIds.add(pair.path("id").asString());
            if ("HARD_NEGATIVE".equals(mode))
                hardNegativeIds.add(pair.path("id").asString());
        }
        var expectedModes = Map.of(
                "IMPLICIT_MECHANISM", 4,
                "EXPLICIT_CONTROL", 2,
                "UNCERTAIN_ALTERNATIVES", 2,
                "HARD_NEGATIVE", 2);
        var expectedDecisions = Map.of("ACCEPT", 6, "DEFER", 2, "NOT_ACCEPT", 2);
        if (!expectedModes.equals(modes)) {
            problems.add(new Problem("V6_BALANCE", "set", "inference modes=" + modes));
        }
        if (!expectedDecisions.equals(decisions)) {
            problems.add(new Problem("V6_BALANCE", "set", "decisions=" + decisions));
        }
        if (set.path("articles").size() != 19 || set.path("pairs").size() != 10) {
            problems.add(new Problem(
                    "V6_SIZE",
                    "set",
                    "expected 19 articles and 10 scored pairs, got " + articles.size() + "/"
                            + set.path("pairs").size()));
        }
        var owner = set.path("ownerContract");
        var declaredImplicit = new HashSet<String>();
        owner.path("requiredImplicitPositivePairIds").forEach(id -> declaredImplicit.add(id.asString()));
        var declaredNegatives = new HashSet<String>();
        owner.path("requiredHardNegativePairIds").forEach(id -> declaredNegatives.add(id.asString()));
        if (!"IMPLICIT_CAUSAL_DISCOVERY".equals(owner.path("primaryGoal").asString())
                || !implicitPositiveIds.equals(declaredImplicit)
                || !hardNegativeIds.equals(declaredNegatives)
                || Double.compare(owner.path("minimumOverallStrictAccuracy").asDouble(), 0.8) != 0
                || Double.compare(owner.path("minimumImplicitPositiveRecall").asDouble(), 1.0) != 0
                || owner.path("v5MaySatisfyPrimaryGoal").asBoolean(true)
                || !owner.path("changeRequiresExplicitOwnerApproval").asBoolean()) {
            problems.add(new Problem(
                    "OWNER_CONTRACT",
                    "set",
                    "implicit-causality owner contract was weakened or no longer matches the frozen pairs"));
        }
    }

    private static void requireEquivalentStatements(
            JsonNode pair, String field, Map<String, JsonNode> articles, List<Problem> problems) {
        var statements = pair.path(field);
        var id = pair.path("id").asString();
        if (!statements.isArray() || statements.isEmpty()) {
            problems.add(new Problem("ENDPOINT_EQUIVALENCE", id, field + " is required for source-claim gold"));
            return;
        }
        var cause = articles.get(pair.path("cause").asString());
        var effect = articles.get(pair.path("effect").asString());
        for (var statement : statements) {
            var value = statement.asString();
            if (value.isBlank() || !contains(cause, value) && !contains(effect, value)) {
                problems.add(new Problem(
                        "ENDPOINT_EQUIVALENCE",
                        id,
                        field + " statement is not grounded in either pair article: " + value));
            }
        }
        var designated = field.startsWith("cause") ? cause : effect;
        var groundedOnDesignatedSide = false;
        for (var statement : statements) groundedOnDesignatedSide |= contains(designated, statement.asString());
        if (!groundedOnDesignatedSide) {
            problems.add(new Problem(
                    "ENDPOINT_EQUIVALENCE", id, field + " has no statement grounded in its designated article"));
        }
    }

    private static void checkIncidentalRelations(
            JsonNode set, Map<String, JsonNode> articles, List<Problem> problems) {
        var ids = new HashSet<String>();
        for (var relation : set.path("incidentalRelations")) {
            var id = relation.path("id").asString();
            if (id.isBlank() || !ids.add(id)) {
                problems.add(new Problem("DUPLICATE_ID", id, "incidental relation id repeated or blank"));
            }
            var article = articles.get(relation.path("article").asString());
            if (article == null) {
                problems.add(new Problem(
                        "UNKNOWN_ARTICLE", id, relation.path("article").asString()));
                continue;
            }
            requireIncidentalStatements(id, "causeStatements", relation.path("causeStatements"), article, problems);
            requireIncidentalStatements(id, "effectStatements", relation.path("effectStatements"), article, problems);
            if (relation.path("reason").asString().isBlank()) {
                problems.add(new Problem("INCIDENTAL_RELATION", id, "reason is required"));
            }
        }
    }

    private static void requireIncidentalStatements(
            String id, String field, JsonNode statements, JsonNode article, List<Problem> problems) {
        if (!statements.isArray() || statements.isEmpty()) {
            problems.add(new Problem("INCIDENTAL_RELATION", id, field + " is required"));
            return;
        }
        for (var statement : statements) {
            if (statement.asString().isBlank() || !contains(article, statement.asString())) {
                problems.add(new Problem(
                        "INCIDENTAL_RELATION",
                        id,
                        field + " is not grounded in " + article.path("id").asString() + ": " + statement.asString()));
            }
        }
    }

    private static boolean contains(JsonNode article, String statement) {
        return article != null && article.path("content").asString().contains(statement);
    }

    private static void requireEndpointTypes(
            JsonNode pair, String side, String typesField, Map<String, JsonNode> articles, List<Problem> problems) {
        var article = articles.get(pair.path(side).asString());
        if (article == null) return;
        var expected = new HashSet<String>();
        article.path("expectedMentions")
                .forEach(mention -> expected.add(mention.path("type").asString()));
        var types = pair.path(typesField);
        if (!types.isArray() || types.isEmpty()) {
            problems.add(new Problem("ENDPOINT_TYPE", pair.path("id").asString(), side + " types are required"));
            return;
        }
        for (var type : types) {
            if (!expected.contains(type.asString())) {
                problems.add(new Problem(
                        "ENDPOINT_TYPE",
                        pair.path("id").asString(),
                        type.asString() + " is not an expected mention of "
                                + article.path("id").asString()));
            }
        }
    }

    private static void checkCausalOrder(
            String pairId, JsonNode cause, JsonNode effect, Map<String, LocalDate> eventDates, List<Problem> problems) {
        var causeDate = eventDates.get(cause.path("id").asString());
        var effectDate = eventDates.get(effect.path("id").asString());
        if (causeDate == null || effectDate == null) {
            return;
        }
        var causePublished = Instant.parse(cause.path("publishedAt").asString());
        var effectPublished = Instant.parse(effect.path("publishedAt").asString());
        if (causeDate.isAfter(effectDate) || causePublished.isAfter(effectPublished)) {
            problems.add(new Problem("CAUSE_AFTER_EFFECT", pairId, causeDate + " / " + effectDate));
        }
        var content = effect.path("content").asString();
        if (DAY_BEFORE.matcher(content).find() && !effectDate.minusDays(1).equals(causeDate)) {
            problems.add(new Problem("RELATIVE_DATE_MISMATCH", pairId, "day-before restatement vs " + causeDate));
        }
        var bare = BARE_WEEKDAY.matcher(content);
        while (bare.find()) {
            var day = DayOfWeek.valueOf(bare.group(1).toUpperCase(Locale.ROOT));
            var back = (effectDate.getDayOfWeek().getValue() - day.getValue() + 7) % 7;
            var meant = effectDate.minusDays(back);
            if (!meant.equals(causeDate)) {
                problems.add(new Problem(
                        "RELATIVE_DATE_MISMATCH",
                        pairId,
                        "\"" + bare.group() + "\" = " + meant + ", cause is " + causeDate));
            }
        }
    }

    private static LocalDate date(Matcher matcher) {
        return LocalDate.of(
                Integer.parseInt(matcher.group(4)),
                Month.valueOf(matcher.group(2).toUpperCase(Locale.ROOT)),
                Integer.parseInt(matcher.group(3)));
    }
}
