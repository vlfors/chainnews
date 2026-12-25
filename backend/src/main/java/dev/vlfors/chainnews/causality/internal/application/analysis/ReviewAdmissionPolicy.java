package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * @deprecated Reproduces historical v5 admission decisions. New reviews use {@link CausalModelEscalationPolicy}
 * through {@link RegisterModelReviewRequest#register}.
 */
@Deprecated
public final class ReviewAdmissionPolicy {
    public static final String VERSION = "review-admission-v5-evidence-first";

    public enum EvidenceClass {
        EXACT_RELATION_CLAIM,
        FULL_GROUNDED_PATH,
        PARTIAL_PATH,
        FACT_INFERENCE_PATH,
        SEARCH_HYPOTHESIS
    }

    public record Input(
            UUID hypothesisId,
            String materialFingerprint,
            String lunaConclusion,
            boolean grounded,
            boolean stale,
            EvidenceClass evidenceClass) {
        public Input {
            Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
            Objects.requireNonNull(evidenceClass, "evidenceClass must not be null");
        }

        public Input(
                UUID hypothesisId,
                String materialFingerprint,
                String lunaConclusion,
                boolean grounded,
                boolean stale,
                boolean mechanismDiscoveryEligible) {
            this(
                    hypothesisId,
                    materialFingerprint,
                    lunaConclusion,
                    grounded,
                    stale,
                    mechanismDiscoveryEligible ? EvidenceClass.PARTIAL_PATH : EvidenceClass.SEARCH_HYPOTHESIS);
        }

        /** Compatibility constructor. Budget is intentionally ignored: it is scheduling, not admission. */
        public Input(
                UUID hypothesisId, String lunaConclusion, boolean grounded, boolean stale, boolean budgetAvailable) {
            this(hypothesisId, "-", lunaConclusion, grounded, stale, EvidenceClass.SEARCH_HYPOTHESIS);
        }
    }

    private final String version;
    private final int recallAuditPercent;

    public ReviewAdmissionPolicy(int recallAuditPercent) {
        this(VERSION, recallAuditPercent);
    }

    public ReviewAdmissionPolicy(String version, int recallAuditPercent) {
        if (version == null || version.isBlank()) throw new IllegalArgumentException("version is required");
        if (recallAuditPercent < 0 || recallAuditPercent > 100)
            throw new IllegalArgumentException("audit percent is 0..100");
        this.version = version;
        this.recallAuditPercent = recallAuditPercent;
    }

    public ReviewAdmissionDecision decide(Input input) {
        Objects.requireNonNull(input, "input must not be null");
        if (input.stale()) return defer("STALE_ANALYSIS");
        if (!input.grounded()) return defer("NO_GROUNDED_CONTEXT");
        if ("SUPPORTED".equals(input.lunaConclusion())) return primary("LUNA_SUPPORTED", 100);
        if ("UNDETERMINED".equals(input.lunaConclusion())) {
            if (input.evidenceClass() == EvidenceClass.EXACT_RELATION_CLAIM) {
                return primary("EXACT_RELATION_CLAIM_REVIEW", 95);
            }
            if (input.evidenceClass() == EvidenceClass.FULL_GROUNDED_PATH) {
                return mechanismDiscovery("FULL_GROUNDED_PATH", 90);
            }
            if (input.evidenceClass() == EvidenceClass.PARTIAL_PATH) {
                return mechanismDiscovery("PARTIAL_GROUNDED_PATH", 75);
            }
            if (input.evidenceClass() == EvidenceClass.FACT_INFERENCE_PATH) {
                return mechanismDiscovery("FACT_INFERENCE_PATH", 65);
            }
        }
        if (("NOT_SUPPORTED".equals(input.lunaConclusion()) || "UNDETERMINED".equals(input.lunaConclusion()))
                && auditMember(input.hypothesisId(), input.materialFingerprint())) {
            return new ReviewAdmissionDecision(
                    ReviewAdmissionDecision.Outcome.RECALL_AUDIT,
                    20,
                    List.of("DETERMINISTIC_RECALL_AUDIT"),
                    version,
                    true);
        }
        return defer(
                input.evidenceClass() == EvidenceClass.SEARCH_HYPOTHESIS
                        ? "SEARCH_HYPOTHESIS_WITHOUT_CAUSAL_EVIDENCE"
                        : "LUNA_WEAK_OR_NEGATIVE");
    }

    public boolean auditMember(UUID hypothesisId) {
        return auditMember(hypothesisId, "-");
    }

    public boolean auditMember(UUID hypothesisId, String materialFingerprint) {
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        if (recallAuditPercent == 0) return false;
        return Math.floorMod(hash(hypothesisId + "|" + Objects.toString(materialFingerprint, "-") + "|" + version), 100)
                < recallAuditPercent;
    }

    private ReviewAdmissionDecision primary(String reason, int priority) {
        return new ReviewAdmissionDecision(
                ReviewAdmissionDecision.Outcome.PRIMARY, priority, List.of(reason), version, false);
    }

    private ReviewAdmissionDecision mechanismDiscovery(String reason, int priority) {
        return new ReviewAdmissionDecision(
                ReviewAdmissionDecision.Outcome.MECHANISM_DISCOVERY,
                priority,
                List.of("MECHANISM_DISCOVERY_REQUIRED", reason),
                version,
                false);
    }

    private ReviewAdmissionDecision defer(String reason) {
        return new ReviewAdmissionDecision(ReviewAdmissionDecision.Outcome.DEFER, 0, List.of(reason), version, false);
    }

    private static int hash(String value) {
        try {
            return ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)))
                    .getInt();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
