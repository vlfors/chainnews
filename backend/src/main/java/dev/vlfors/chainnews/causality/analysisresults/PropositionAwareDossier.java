package dev.vlfors.chainnews.causality.analysisresults;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** One immutable, endpoint-complete input shared by Luna, Terra and Sol. */
public record PropositionAwareDossier(
        int contractVersion,
        UUID analysisId,
        CausalHypothesisSnapshot hypothesis,
        List<Evidence> evidenceCatalog,
        String materialFingerprint) {
    public static final int CONTRACT_VERSION = 1;

    public PropositionAwareDossier {
        if (contractVersion != CONTRACT_VERSION) throw new IllegalArgumentException("unsupported dossier contract");
        Objects.requireNonNull(analysisId, "analysisId must not be null");
        Objects.requireNonNull(hypothesis, "hypothesis must not be null");
        evidenceCatalog = List.copyOf(Objects.requireNonNull(evidenceCatalog));
        if (evidenceCatalog.isEmpty()) throw new IllegalArgumentException("dossier evidence must not be empty");
        var expected = fingerprint(hypothesis, evidenceCatalog);
        if (!expected.equals(materialFingerprint)) throw new IllegalArgumentException("dossier fingerprint mismatch");
    }

    public static PropositionAwareDossier capture(
            UUID analysisId, CausalHypothesisSnapshot hypothesis, Set<String> selectedEvidenceIds) {
        var catalog = new ArrayList<Evidence>();
        add(catalog, hypothesis.source(), "SOURCE", selectedEvidenceIds);
        add(catalog, hypothesis.target(), "TARGET", selectedEvidenceIds);
        // A semantic/search hypothesis is a question for the reviewers, not source evidence. Only an
        // extracted source claim may enter the dossier as relation-level evidence.
        if (!hypothesis.sourceClaimIds().isEmpty()) {
            catalog.add(new Evidence(
                    hypothesis.proposition().materialFingerprint(),
                    hypothesis.source().endpointId(),
                    hypothesis.target().endpointId(),
                    null,
                    null,
                    hypothesis.proposition().content(),
                    "RELATION_CLAIM"));
        }
        return new PropositionAwareDossier(
                CONTRACT_VERSION, analysisId, hypothesis, catalog, fingerprint(hypothesis, catalog));
    }

    public Set<String> evidenceIds() {
        return evidenceCatalog.stream().map(Evidence::evidenceId).collect(Collectors.toUnmodifiableSet());
    }

    private static void add(
            List<Evidence> catalog, CausalEndpointSnapshot endpoint, String side, Set<String> selected) {
        endpoint.evidence().stream()
                .filter(item -> selected.contains(item.provenanceFingerprint()))
                .forEach(item -> catalog.add(new Evidence(
                        item.provenanceFingerprint(),
                        null,
                        null,
                        endpoint.endpointId(),
                        item.articleId(),
                        item.quote(),
                        side + "_MENTION")));
    }

    private static String fingerprint(CausalHypothesisSnapshot hypothesis, List<Evidence> evidence) {
        return sha256(String.join(
                "|",
                "proposition-aware-dossier-v1",
                hypothesis.materialFingerprint(),
                evidence.stream().map(Evidence::canonical).sorted().collect(Collectors.joining(","))));
    }

    private static String sha256(String canonical) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public record Evidence(
            String evidenceId,
            UUID causeEndpointId,
            UUID effectEndpointId,
            UUID endpointId,
            UUID articleId,
            String statement,
            String kind) {
        public Evidence {
            if (evidenceId == null || !evidenceId.matches("^[0-9a-f]{64}$")) {
                throw new IllegalArgumentException("evidenceId must be a SHA-256 hex fingerprint");
            }
            if (statement == null || statement.isBlank()) throw new IllegalArgumentException("statement is blank");
            if (kind == null || kind.isBlank()) throw new IllegalArgumentException("kind is blank");
            var relation = causeEndpointId != null || effectEndpointId != null;
            if (relation != (causeEndpointId != null && effectEndpointId != null)) {
                throw new IllegalArgumentException("relation evidence requires both endpoints");
            }
            if (!relation && endpointId == null) throw new IllegalArgumentException("mention evidence needs endpoint");
        }

        String canonical() {
            return String.join(
                    "|",
                    evidenceId,
                    value(causeEndpointId),
                    value(effectEndpointId),
                    value(endpointId),
                    value(articleId),
                    statement,
                    kind);
        }

        private static String value(Object value) {
            return value == null ? "-" : value.toString();
        }
    }
}
