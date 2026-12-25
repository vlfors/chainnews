package dev.vlfors.chainnews.events.causalcontext;

import java.util.Objects;
import java.util.UUID;

/** One immutable version used to assemble a reviewer dossier. */
public record DossierDependency(String kind, UUID id, long version, String state, String fingerprint) {
    public DossierDependency {
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(id, "id must not be null");
        if (version < 0) throw new IllegalArgumentException("negative dependency version");
        Objects.requireNonNull(state, "state must not be null");
        Objects.requireNonNull(fingerprint, "fingerprint must not be null");
    }

    public String canonical() {
        return kind + "/" + id + "/" + version + "/" + state + "/" + fingerprint;
    }
}
