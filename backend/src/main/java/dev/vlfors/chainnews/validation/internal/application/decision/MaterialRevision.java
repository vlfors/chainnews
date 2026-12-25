package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.application.port.AssessmentDetail;
import dev.vlfors.chainnews.validation.internal.domain.RevisionReason;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * REL-75: what makes a final decision worth revising. A restatement with the same evidence
 * fingerprint is not new evidence. A new proposition or changed counter evidence is.
 */
public final class MaterialRevision {
    public static final String VERSION = "decision-revision-v2";

    private MaterialRevision() {}

    public record Snapshot(
            String factsFingerprint,
            String evidenceFingerprint,
            String temporalProvenance,
            int propositionContractVersion,
            String counterEvidenceFingerprint,
            String alternativesFingerprint,
            String rulesVersion) {}

    public static List<RevisionReason> reasons(Snapshot before, Snapshot now) {
        Objects.requireNonNull(before, "before must not be null");
        Objects.requireNonNull(now, "now must not be null");
        var reasons = new ArrayList<RevisionReason>();
        if (!Objects.equals(before.factsFingerprint(), now.factsFingerprint())
                || !Objects.equals(before.evidenceFingerprint(), now.evidenceFingerprint())
                || !Objects.equals(before.temporalProvenance(), now.temporalProvenance())
                || before.propositionContractVersion() != now.propositionContractVersion()
                || !Objects.equals(before.counterEvidenceFingerprint(), now.counterEvidenceFingerprint())) {
            reasons.add(RevisionReason.NEW_EVIDENCE);
        }
        if (!Objects.equals(before.alternativesFingerprint(), now.alternativesFingerprint())) {
            reasons.add(RevisionReason.ALTERNATIVES_CHANGED);
        }
        if (!Objects.equals(before.rulesVersion(), now.rulesVersion())) {
            reasons.add(RevisionReason.RULES_CHANGED);
        }
        return List.copyOf(reasons);
    }

    public static Snapshot snapshot(AssessmentDetail detail, String rulesVersion) {
        var facts = (detail.source() == null ? "-" : detail.source().factsFingerprint()) + "|"
                + (detail.target() == null ? "-" : detail.target().factsFingerprint());
        var evidence = detail.evidenceCatalog().stream()
                .map(item -> String.valueOf(item.provenanceFingerprint()))
                .sorted()
                .collect(Collectors.joining(","));
        var temporal = detail.temporal() == null
                ? "-"
                : detail.temporal().policyVersion() + "/"
                        + String.join(",", detail.temporal().reasonCodes());
        var proposition =
                detail.evidenceCatalog().stream().anyMatch(item -> "PROPOSITION".equals(item.claimKind())) ? 2 : 1;
        var counter = detail.evidenceLinks().stream()
                .filter(link ->
                        link.evidenceRole() != null && link.evidenceRole().contains("COUNTER"))
                .map(link -> link.evidenceId() + "/" + link.evidenceRole())
                .sorted()
                .collect(Collectors.joining(","));
        var alternatives = detail.alternativeCauses().stream()
                .filter(alternative -> "MATERIAL".equals(alternative.relativePlausibility())
                        || "COMPARABLE".equals(alternative.relativePlausibility())
                        || "HIGHER".equals(alternative.relativePlausibility()))
                .flatMap(alternative -> alternative.evidenceIds().stream())
                .sorted()
                .distinct()
                .collect(Collectors.joining(","));
        return new Snapshot(facts, evidence, temporal, proposition, counter, alternatives, rulesVersion);
    }

    public static String fingerprint(Snapshot snapshot) {
        return ValidationFingerprint.sha256(String.join(
                "|",
                VERSION,
                String.valueOf(snapshot.factsFingerprint()),
                String.valueOf(snapshot.evidenceFingerprint()),
                String.valueOf(snapshot.temporalProvenance()),
                Integer.toString(snapshot.propositionContractVersion()),
                String.valueOf(snapshot.counterEvidenceFingerprint()),
                String.valueOf(snapshot.alternativesFingerprint()),
                String.valueOf(snapshot.rulesVersion())));
    }
}
