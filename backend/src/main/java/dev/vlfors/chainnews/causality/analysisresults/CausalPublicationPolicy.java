package dev.vlfors.chainnews.causality.analysisresults;

import java.util.Objects;

/** Publication authority is independent from assessment: only the assessed proposition may be projected. */
public final class CausalPublicationPolicy {
    private CausalPublicationPolicy() {}

    public static Decision decide(CausalHypothesisSnapshot hypothesis, Conclusion conclusion, InputState inputState) {
        Objects.requireNonNull(hypothesis);
        Objects.requireNonNull(conclusion);
        Objects.requireNonNull(inputState);
        if (inputState == InputState.WRONG_BINDING || hypothesis.selfCollapsed()) return blocked("RECONCILE_IDENTITY");
        if (inputState != InputState.CURRENT_VALID) return blocked("INPUT_NOT_CURRENT_VALID");
        if (conclusion != Conclusion.SUPPORTED) return blocked("PROPOSITION_NOT_SUPPORTED");
        if (hypothesis.source().eventId() == null || hypothesis.target().eventId() == null) {
            return blocked("UNRESOLVED_ENDPOINT");
        }
        var proposition = hypothesis.proposition();
        if (proposition.polarity() != CausalPropositionSnapshot.Polarity.POSITIVE) {
            return blocked("NON_POSITIVE_PROPOSITION");
        }
        if (proposition.modality() != CausalPropositionSnapshot.Modality.OCCURRED
                && proposition.modality() != CausalPropositionSnapshot.Modality.ONGOING) {
            return blocked("NON_OCCURRED_PROPOSITION");
        }
        if (!proposition.conditions().isEmpty()) return blocked("CONDITIONAL_PROPOSITION");
        return new Decision(true, proposition.operator().name(), "PUBLISHABLE");
    }

    private static Decision blocked(String reason) {
        return new Decision(false, null, reason);
    }

    public record Decision(boolean publishable, String relationType, String reason) {}

    public enum Conclusion {
        SUPPORTED,
        NOT_SUPPORTED,
        UNDETERMINED,
        CONTESTED
    }

    public enum InputState {
        CURRENT_VALID,
        STALE,
        WRONG_BINDING,
        TECHNICAL_BLOCKED
    }
}
