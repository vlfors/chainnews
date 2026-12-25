package dev.vlfors.chainnews.candidates.internal.adapter.configuration;

/** Pure startup decision for the single configuration row. */
public enum CandidateConfigurationDecision {
    INSERT,
    REJECT_OLDER,
    REJECT_MISMATCH,
    UNCHANGED,
    ACTIVATE;

    public static CandidateConfigurationDecision of(
            long localGeneration, String localFingerprint, Long storedGeneration, String storedFingerprint) {
        if (storedGeneration == null) return INSERT;
        if (localGeneration < storedGeneration) return REJECT_OLDER;
        if (localGeneration == storedGeneration) {
            return localFingerprint.equals(storedFingerprint) ? UNCHANGED : REJECT_MISMATCH;
        }
        return ACTIVATE;
    }

    /**
     * A policy version names one content digest for good. Canonical values start with
     * searchVersion|typeVersion|typeDigest|entityVersion|entityDigest.
     */
    public static boolean policyConflict(String storedCanonicalValue, String localCanonicalValue) {
        var stored = storedCanonicalValue.split("\\|", -1);
        var local = localCanonicalValue.split("\\|", -1);
        if (stored.length < 5 || local.length < 5) throw new IllegalArgumentException("invalid canonical config value");
        return stored[1].equals(local[1]) && !stored[2].equals(local[2])
                || stored[3].equals(local[3]) && !stored[4].equals(local[4]);
    }
}
