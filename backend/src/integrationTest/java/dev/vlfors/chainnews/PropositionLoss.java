package dev.vlfors.chainnews;

/** First observable stage at which a stored proposition stopped being pair evidence. */
final class PropositionLoss {
    private PropositionLoss() {}

    static String stage(boolean stored, boolean pendingExists, boolean pendingVisible, boolean canonical) {
        if (!stored) return "MODEL_OMITTED";
        if (canonical) return "NONE";
        if (pendingVisible) return "PENDING_VISIBLE";
        if (pendingExists) return "PENDING_EXCLUDED";
        return "CANONICAL_LINK_MISSING";
    }

    /** REL-140 funnel: names the first failed boundary using one denominator for every stage. */
    static String firstStage(
            boolean extracted,
            String extractionStatus,
            boolean endpointsDiscovered,
            boolean candidateBinding,
            boolean canonicalBinding) {
        if (!extracted) return extractionStatus == null ? "PROPOSITION_EXTRACTION_MISSING" : extractionStatus;
        if (!endpointsDiscovered) return "ENDPOINT_DISCOVERY_MISSING";
        if (!candidateBinding) return "CANDIDATE_BINDING_MISSING";
        if (!canonicalBinding) return "FINAL_CANONICAL_BINDING_MISSING";
        return "NONE";
    }
}
