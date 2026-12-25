package dev.vlfors.chainnews.causality.internal.application.port;

/** Converts a transport JSON report into the stable, audit-only-fields-free material used by a review key. */
@FunctionalInterface
public interface VerificationReportMaterializer {
    String material(String verificationReportJson);

    static VerificationReportMaterializer identity() {
        return report -> report;
    }
}
