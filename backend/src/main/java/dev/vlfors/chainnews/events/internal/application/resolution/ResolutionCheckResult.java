package dev.vlfors.chainnews.events.internal.application.resolution;

/**
 * Three-valued result used by deterministic event-resolution checks.
 */
public enum ResolutionCheckResult {
    PASS,
    FAIL,
    UNKNOWN
}
