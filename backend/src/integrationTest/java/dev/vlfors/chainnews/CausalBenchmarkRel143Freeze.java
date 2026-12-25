package dev.vlfors.chainnews;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Immutable REL-143 corpus/checksum admission checked before any provider client can dispatch. */
final class CausalBenchmarkRel143Freeze {
    static final String CONTRACT_VERSION = "rel-143-frozen-topics-v1";
    static final String MANIFEST_VERSION = "rel-143-freeze-manifest-v1";
    static final Set<String> REQUIRED_FAMILIES =
            Set.of("HEALTHCARE_REGULATION", "CYBERSECURITY_INFRASTRUCTURE", "URBAN_ENVIRONMENT");

    private CausalBenchmarkRel143Freeze() {}

    static boolean applies(JsonNode dataset) {
        return CONTRACT_VERSION.equals(
                dataset.path("rel143Contract").path("version").asString());
    }

    static Path defaultManifest(Path datasetPath) {
        var file = datasetPath.getFileName().toString();
        var base = file.endsWith(".json") ? file.substring(0, file.length() - ".json".length()) : file;
        return datasetPath.resolveSibling(base + ".manifest.json");
    }

    static Map<String, Object> require(Path datasetPath, Path manifestPath, JsonNode dataset, ObjectMapper json)
            throws IOException {
        if (!applies(dataset)) return Map.of();
        if (!Files.isRegularFile(datasetPath) || !Files.isRegularFile(manifestPath)) {
            throw new IllegalStateException("REL-143 dataset and freeze manifest are required before paid dispatch");
        }
        var manifest = json.readTree(Files.readString(manifestPath));
        var contract = dataset.path("rel143Contract");
        require(MANIFEST_VERSION.equals(manifest.path("version").asString()), "manifest version");
        require(
                dataset.path("datasetId")
                        .asString()
                        .equals(manifest.path("datasetId").asString()),
                "dataset id");
        require(
                dataset.path("labelsFrozen").asBoolean(false)
                        && contract.path("labelsFrozenBeforeExecution").asBoolean(false)
                        && contract.path("tuningAfterFreezeForbidden").asBoolean(false)
                        && contract.path("sharedPaidRunRequired").asBoolean(false),
                "freeze policy");
        require(thresholds(contract.path("scriptedThresholdsPerTopic"), 1.0), "scripted thresholds");
        require(thresholds(contract.path("paidThresholdsPerTopic"), 0.8), "paid thresholds");

        var datasetCanonical = sha256(dataset.toString());
        var datasetFile = sha256(Files.readAllBytes(datasetPath));
        requireChecksum(
                datasetCanonical, manifest.path("canonicalDatasetSha256").asString(), "canonical dataset checksum");
        requireChecksum(datasetFile, manifest.path("fileSha256").asString(), "dataset file checksum");

        var declaredFamilies = values(contract.path("requiredTopicFamilies"));
        require(declaredFamilies.equals(REQUIRED_FAMILIES), "required topic families");
        var metadata = index(contract.path("topicFamilies"));
        var frozen = index(manifest.path("topicFamilies"));
        require(
                metadata.keySet().equals(REQUIRED_FAMILIES) && frozen.keySet().equals(REQUIRED_FAMILIES),
                "topic-family manifest coverage");

        var articleCoverage = new LinkedHashSet<String>();
        var pairCoverage = new LinkedHashSet<String>();
        var topicReports = new ArrayList<Map<String, Object>>();
        for (var family : REQUIRED_FAMILIES.stream().sorted().toList()) {
            var contractFamily = metadata.get(family);
            var manifestFamily = frozen.get(family);
            var articleIds = orderedValues(contractFamily.path("articleIds"));
            var pairIds = orderedValues(contractFamily.path("pairIds"));
            require(articleIds.equals(orderedValues(manifestFamily.path("articleIds"))), family + " articles");
            require(pairIds.equals(orderedValues(manifestFamily.path("pairIds"))), family + " pairs");
            require(Collections.disjoint(articleCoverage, articleIds), family + " article overlap");
            require(Collections.disjoint(pairCoverage, pairIds), family + " pair overlap");
            articleCoverage.addAll(articleIds);
            pairCoverage.addAll(pairIds);
            require(articleIds.equals(ids(dataset.path("articles"), family)), family + " article partition");
            require(pairIds.equals(ids(dataset.path("pairs"), family)), family + " pair partition");
            var fingerprint = sha256(topicProjection(dataset, family, json).toString());
            requireChecksum(fingerprint, manifestFamily.path("canonicalSha256").asString(), family + " checksum");
            topicReports.add(Map.of(
                    "id",
                    family,
                    "canonicalSha256",
                    fingerprint,
                    "articleIds",
                    List.copyOf(articleIds),
                    "pairIds",
                    List.copyOf(pairIds)));
        }
        require(articleCoverage.equals(allIds(dataset.path("articles"))), "article partition completeness");
        require(pairCoverage.equals(allIds(dataset.path("pairs"))), "pair partition completeness");

        var report = new LinkedHashMap<String, Object>();
        report.put("version", MANIFEST_VERSION);
        report.put("datasetId", dataset.path("datasetId").asString());
        report.put("datasetPath", datasetPath.toAbsolutePath().normalize().toString());
        report.put("manifestPath", manifestPath.toAbsolutePath().normalize().toString());
        report.put("fileSha256", datasetFile);
        report.put("canonicalDatasetSha256", datasetCanonical);
        report.put("topicFamilies", List.copyOf(topicReports));
        report.put("pass", true);
        return Map.copyOf(report);
    }

    private static JsonNode topicProjection(JsonNode dataset, String family, ObjectMapper json) {
        var projection = json.createObjectNode();
        projection.put("topicFamily", family);
        var articles = projection.putArray("articles");
        dataset.path("articles").forEach(article -> {
            if (family.equals(article.path("topicFamily").asString())) articles.add(article.deepCopy());
        });
        var pairs = projection.putArray("pairs");
        dataset.path("pairs").forEach(pair -> {
            if (family.equals(pair.path("topicFamily").asString())) pairs.add(pair.deepCopy());
        });
        return projection;
    }

    private static Map<String, JsonNode> index(JsonNode families) {
        var result = new LinkedHashMap<String, JsonNode>();
        if (!families.isArray()) throw new IllegalStateException("REL-143 topic families are required");
        families.forEach(family -> {
            var id = family.path("id").asString();
            if (id.isBlank() || result.put(id, family) != null) {
                throw new IllegalStateException("REL-143 topic family ids must be unique");
            }
        });
        return result;
    }

    private static LinkedHashSet<String> ids(JsonNode nodes, String family) {
        var result = new LinkedHashSet<String>();
        nodes.forEach(node -> {
            if (family.equals(node.path("topicFamily").asString()))
                result.add(node.path("id").asString());
        });
        return result;
    }

    private static LinkedHashSet<String> allIds(JsonNode nodes) {
        var result = new LinkedHashSet<String>();
        nodes.forEach(node -> result.add(node.path("id").asString()));
        return result;
    }

    private static LinkedHashSet<String> orderedValues(JsonNode values) {
        if (!values.isArray()) throw new IllegalStateException("REL-143 id list is required");
        var result = new LinkedHashSet<String>();
        values.forEach(value -> result.add(value.asString()));
        return result;
    }

    private static Set<String> values(JsonNode values) {
        return Set.copyOf(orderedValues(values));
    }

    private static boolean thresholds(JsonNode thresholds, double strict) {
        return Double.compare(thresholds.path("minimumStrictAccuracy").asDouble(-1), strict) == 0
                && Double.compare(
                                thresholds.path("minimumImplicitPositiveRecall").asDouble(-1), 1.0)
                        == 0
                && thresholds.path("maximumFalseAccepts").asInt(-1) == 0;
    }

    private static void require(boolean condition, String field) {
        if (!condition) throw new IllegalStateException("REL-143 frozen corpus mismatch: " + field);
    }

    private static void requireChecksum(String actual, String expected, String field) {
        if (!actual.equals(expected)) {
            throw new IllegalStateException(
                    "REL-143 frozen corpus mismatch: " + field + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static String sha256(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
