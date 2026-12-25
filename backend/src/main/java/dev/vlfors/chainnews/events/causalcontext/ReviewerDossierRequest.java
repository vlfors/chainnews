package dev.vlfors.chainnews.events.causalcontext;

import java.util.Objects;

/** Exact source/target versions requested for one directed reviewer hypothesis. */
public record ReviewerDossierRequest(EventContextRequest source, EventContextRequest target) {
    public ReviewerDossierRequest {
        Objects.requireNonNull(source, "source must not be null");
        Objects.requireNonNull(target, "target must not be null");
        if (source.eventId().equals(target.eventId())) throw new IllegalArgumentException("self dossier");
    }
}
