package dev.vlfors.chainnews.validation.internal.domain;

/** Accepted relation types; {@code CAUSES} is never accepted automatically by policy v1. */
public enum RelationType {
    CAUSES,
    CONTRIBUTES_TO
}
