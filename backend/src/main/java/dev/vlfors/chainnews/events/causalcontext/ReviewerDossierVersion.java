package dev.vlfors.chainnews.events.causalcontext;

import java.util.Objects;

/** Material version expected by the short transaction that applies a reviewer result. */
public record ReviewerDossierVersion(ReviewerDossierRequest request, String dossierFingerprint) {
    public ReviewerDossierVersion {
        Objects.requireNonNull(request, "request must not be null");
        if (dossierFingerprint == null || !dossierFingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("dossierFingerprint must be a sha-256 hex value");
        }
    }
}
