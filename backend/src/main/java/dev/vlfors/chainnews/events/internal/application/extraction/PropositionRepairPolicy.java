package dev.vlfors.chainnews.events.internal.application.extraction;

/**
 * REL-77: a proposition repair may be requested only when the response fails a structural
 * binding check. Absence of a cue word is not a reason to call the model again.
 */
public final class PropositionRepairPolicy {
    private PropositionRepairPolicy() {}

    public static boolean structuralRepair(String reason) {
        return "UNKNOWN_MENTION_KEY".equals(reason)
                || "MENTION_REJECTED".equals(reason)
                || "SPEECH_ACT_PROXY_ENDPOINT".equals(reason);
    }
}
