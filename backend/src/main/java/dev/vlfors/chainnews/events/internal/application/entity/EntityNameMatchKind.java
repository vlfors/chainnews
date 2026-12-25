package dev.vlfors.chainnews.events.internal.application.entity;

public enum EntityNameMatchKind {
    CANONICAL_NAME,
    CONFIRMED_ALIAS,
    /** Matched by a typed identifier such as a ticker (REL-38). */
    IDENTIFIER
}
