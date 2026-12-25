package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;

import java.util.Objects;

/**
 * Facts derived from one immutable EventMention for candidate verification.
 *
 * <p>{@code restatedCause}: the article states this mention as the cause of another mention, so it usually
 * restates an earlier event with the effect's date and looser wording.</p>
 */
public record MentionResolutionFacts(
        EventType eventType,
        NormalizedEventTime time,
        ConfirmedIdentityFacts identities,
        EventLifecycleStatus lifecycle,
        boolean restatedCause,
        String rawTypeLabel,
        String classificationState,
        long classificationVersion,
        boolean contentGrounded) {
    public MentionResolutionFacts(
            EventType eventType,
            NormalizedEventTime time,
            ConfirmedIdentityFacts identities,
            EventLifecycleStatus lifecycle) {
        this(
                eventType,
                time,
                identities,
                lifecycle,
                false,
                eventType == null ? "UNCLASSIFIED" : eventType.name(),
                eventType == null ? "UNCLASSIFIED" : "MAPPED",
                1,
                false);
    }

    public MentionResolutionFacts(
            EventType eventType,
            NormalizedEventTime time,
            ConfirmedIdentityFacts identities,
            EventLifecycleStatus lifecycle,
            boolean restatedCause) {
        this(
                eventType,
                time,
                identities,
                lifecycle,
                restatedCause,
                eventType == null ? "UNCLASSIFIED" : eventType.name(),
                eventType == null ? "UNCLASSIFIED" : "MAPPED",
                1,
                false);
    }

    public MentionResolutionFacts(
            EventType eventType,
            NormalizedEventTime time,
            ConfirmedIdentityFacts identities,
            EventLifecycleStatus lifecycle,
            boolean restatedCause,
            String rawTypeLabel,
            String classificationState,
            long classificationVersion) {
        this(
                eventType,
                time,
                identities,
                lifecycle,
                restatedCause,
                rawTypeLabel,
                classificationState,
                classificationVersion,
                false);
    }

    public MentionResolutionFacts {
        Objects.requireNonNull(time, "time must not be null");
        Objects.requireNonNull(identities, "identities must not be null");
        Objects.requireNonNull(lifecycle, "lifecycle must not be null");
        rawTypeLabel = rawTypeLabel == null && eventType != null ? eventType.name() : rawTypeLabel;
        rawTypeLabel = Objects.requireNonNull(rawTypeLabel, "rawTypeLabel must not be null")
                .strip();
        classificationState = Objects.requireNonNull(classificationState, "classificationState must not be null")
                .strip();
        if (rawTypeLabel.isEmpty() || classificationState.isEmpty() || classificationVersion <= 0) {
            throw new IllegalArgumentException("classification metadata must be present");
        }
        if ((eventType != null) != "MAPPED".equals(classificationState)) {
            throw new IllegalArgumentException("only MAPPED source facts may have an EventType");
        }
    }

    public boolean unresolvedClassification() {
        return eventType == null;
    }

    public String effectiveTypeLabel() {
        return eventType == null ? classificationState + ":" + rawTypeLabel : eventType.name();
    }
}
