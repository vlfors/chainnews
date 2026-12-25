package dev.vlfors.chainnews;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Deterministic REL-101 holdout: changed surface form, unchanged frozen causal semantics. */
final class CausalBenchmarkMetamorphic {
    static final String VERSION = "causal-metamorphic-v1";
    static final int DATE_SHIFT_DAYS = 35;
    private static final Pattern FULL_DATE =
            Pattern.compile("(?:Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday), "
                    + "(?:January|February|March|April|May|June|July|August|September|October|November|December) "
                    + "\\d{1,2}, \\d{4}");
    private static final DateTimeFormatter FULL_DATE_FORMAT =
            DateTimeFormatter.ofPattern("EEEE, MMMM d, uuuu", Locale.ENGLISH);
    private static final Map<String, String> RENAMES = renames();

    private CausalBenchmarkMetamorphic() {}

    static ObjectNode transform(JsonNode source, long seed, JsonMapper json) {
        var transformed = (ObjectNode) source.deepCopy();
        for (var article : transformed.withArray("articles")) {
            var object = (ObjectNode) article;
            object.put("title", wording(object.path("title").asString()));
            object.put("content", shiftDates(wording(object.path("content").asString())));
            object.put(
                    "publishedAt",
                    Instant.parse(object.path("publishedAt").asString())
                            .plus(Duration.ofDays(DATE_SHIFT_DAYS))
                            .toString());
            for (var mention : object.withArray("expectedMentions")) {
                ((ObjectNode) mention)
                        .put("statement", wording(mention.path("statement").asString()));
            }
        }
        for (var pair : transformed.withArray("pairs")) {
            rewriteStatements((ObjectNode) pair, "causeEquivalentStatements");
            rewriteStatements((ObjectNode) pair, "effectEquivalentStatements");
            rewriteMechanismEvidence((ObjectNode) pair);
        }
        for (var relation : transformed.withArray("incidentalRelations")) {
            rewriteStatements((ObjectNode) relation, "causeStatements");
            rewriteStatements((ObjectNode) relation, "effectStatements");
        }
        shuffle(transformed.withArray("articles"), seed);
        shuffle(transformed.withArray("pairs"), seed ^ 0x5DEECE66DL);
        var metadata = transformed.putObject("metamorphicDerivative");
        metadata.put("version", VERSION);
        metadata.put("seed", seed);
        metadata.put("dateShiftDays", DATE_SHIFT_DAYS);
        metadata.putArray("invariants")
                .add("PAIR_IDS")
                .add("GOLD_LABELS")
                .add("ENDPOINT_TYPES")
                .add("EXPECTED_DECISIONS")
                .add("MINIMUM_STAGES");
        metadata.putArray("surfaceChanges")
                .add("RENAMED_ENTITIES_AND_ASSETS")
                .add("SHIFTED_DATES")
                .add("PARAPHRASED_WORDING")
                .add("SHUFFLED_ARTICLES_AND_PAIRS")
                .add("UNSEEN_COBALT_DOMAIN");
        return transformed;
    }

    private static void rewriteStatements(ObjectNode owner, String field) {
        if (!owner.path(field).isArray()) return;
        var rewritten = new ArrayList<String>();
        owner.withArray(field).forEach(statement -> rewritten.add(wording(statement.asString())));
        var target = owner.putArray(field);
        rewritten.forEach(target::add);
    }

    private static void rewriteMechanismEvidence(ObjectNode pair) {
        if (!pair.path("mechanismEvidence").isArray()) return;
        for (var evidence : pair.withArray("mechanismEvidence")) {
            if (evidence instanceof ObjectNode object) {
                object.put("statement", wording(object.path("statement").asString()));
            }
        }
    }

    static Map<String, String> goldSemantics(JsonNode dataset) {
        var semantics = new TreeMap<String, String>();
        for (var pair : dataset.path("pairs")) {
            semantics.put(
                    pair.path("id").asString(),
                    List.of(
                                    pair.path("cause").asString(),
                                            pair.path("effect").asString(),
                                    pair.path("intermediate").asString(),
                                            pair.path("edge").asString(),
                                    pair.path("label").asString(),
                                            pair.path("expectedDecision").asString(),
                                    pair.path("minimumStage").asString(), values(pair.path("causeTypes")),
                                    values(pair.path("effectTypes")), values(pair.path("expectedLegs")))
                            .toString());
        }
        return Map.copyOf(semantics);
    }

    private static String values(JsonNode node) {
        var values = new ArrayList<String>();
        node.forEach(value -> values.add(value.isValueNode() ? value.asString() : value.toString()));
        return values.toString();
    }

    private static void shuffle(ArrayNode node, long seed) {
        var values = new ArrayList<JsonNode>();
        node.forEach(values::add);
        Collections.shuffle(values, new Random(seed));
        node.removeAll();
        values.forEach(node::add);
    }

    private static String wording(String value) {
        var transformed = value;
        for (var rename : RENAMES.entrySet()) transformed = transformed.replace(rename.getKey(), rename.getValue());
        return transformed
                .replace(" after ", " following ")
                .replace(" said", " reported")
                .replace(" rose", " advanced")
                .replace(" fell", " declined");
    }

    private static String shiftDates(String value) {
        var matcher = FULL_DATE.matcher(value);
        var shifted = new StringBuffer();
        while (matcher.find()) {
            var date = LocalDate.parse(matcher.group(), FULL_DATE_FORMAT).plusDays(DATE_SHIFT_DAYS);
            matcher.appendReplacement(shifted, Matcher.quoteReplacement(FULL_DATE_FORMAT.format(date)));
        }
        matcher.appendTail(shifted);
        return shifted.toString();
    }

    private static Map<String, String> renames() {
        var values = new LinkedHashMap<String, String>();
        // Longest surface forms first so replacement is deterministic.
        values.put("US Commerce Department", "Arcturus Trade Authority");
        values.put("Saudi Arabia", "Norland");
        values.put("Samsung Electronics", "Vela Systems");
        values.put("Riot Platforms", "Kestrel Compute");
        values.put("Brent crude", "cobalt futures");
        values.put("Brent", "Cobalt futures");
        values.put("NVIDIA", "Aster Compute");
        values.put("Saudi", "Norland");
        values.put("bitcoin", "carbon credits");
        values.put("Bitcoin", "Carbon credits");
        values.put("oil", "cobalt");
        values.put("Wheat", "Lithium carbonate");
        values.put("wheat", "lithium carbonate");
        values.put("port", "refinery");
        values.put("berth", "processing line");
        values.put("grain", "mineral");
        return Map.copyOf(values);
    }
}
