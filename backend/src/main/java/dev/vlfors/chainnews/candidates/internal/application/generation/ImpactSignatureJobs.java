package dev.vlfors.chainnews.candidates.internal.application.generation;

/** Idempotent signature work: the same facts fingerprint is not generated twice. */
public final class ImpactSignatureJobs {
    private ImpactSignatureJobs() {}

    public enum Decision {
        RUN,
        SKIP
    }

    public static Decision decide(String storedFingerprint, String storedStatus, String nextFingerprint) {
        if (nextFingerprint == null || nextFingerprint.isBlank()) {
            throw new IllegalArgumentException("facts fingerprint must not be blank");
        }
        if (storedFingerprint != null
                && storedFingerprint.equals(nextFingerprint)
                && ("DONE".equals(storedStatus) || "SUCCESS".equals(storedStatus))) {
            return Decision.SKIP;
        }
        return Decision.RUN;
    }

    /** A generator failure retries until this attempt, then the job is terminal. */
    public static final int MAX_ATTEMPTS = 3;

    /** RETRY while attempts remain. The attempt count already includes the claim that just failed. */
    public static String failure(int attemptCount) {
        if (attemptCount >= MAX_ATTEMPTS) return "FAILED";
        return "RETRY";
    }
}
