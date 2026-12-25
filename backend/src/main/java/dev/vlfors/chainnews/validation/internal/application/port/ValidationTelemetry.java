package dev.vlfors.chainnews.validation.internal.application.port;

/** Bounded-cardinality metrics; labels are enums and versions, never IDs or text. */
public interface ValidationTelemetry {
    void inbox(String outcome);
    /** REL-59: a final decision met a new analysis — KEPT or REVISED. */
    default void revision(String outcome) {}

    void hypothesis(String outcome);

    void decision(String outcome, String reasonCode, String decisionPolicyVersion);

    void verification(String section, String verdict, String reasonCode);

    void evidence(String resolutionStatus);
    /** Policy support score; explicitly not a probability. */
    void supportScore(double score);

    void relation(String change);

    void staleGeneration();

    void latency(long millis);
}
