package dev.vlfors.chainnews.validation.internal.domain;

/** REL-78: unresolved proposition evidence is not an activation input. */
public final class PendingBinding {
    public static final String ORIGIN = "PROPOSITION_PENDING_BINDING";

    private PendingBinding() {}

    public static boolean blocksActivation(String origin) {
        return origin != null && (origin.equals(ORIGIN) || origin.startsWith(ORIGIN + "+"));
    }
}
