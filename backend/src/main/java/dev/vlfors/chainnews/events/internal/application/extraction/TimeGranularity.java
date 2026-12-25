package dev.vlfors.chainnews.events.internal.application.extraction;

/**
 * Resolution of a normalized event time value.
 */
public enum TimeGranularity {
    INSTANT,
    DAY,
    MONTH,
    YEAR,
    UNKNOWN
}
