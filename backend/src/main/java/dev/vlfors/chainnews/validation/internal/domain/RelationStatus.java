package dev.vlfors.chainnews.validation.internal.domain;

/**
 * Status of a relation version. History rows are immutable: a version becomes {@code SUPERSEDED}
 * by the existence of a later version, never by an update.
 */
public enum RelationStatus {
    ACTIVE,
    REVOKED,
    SUPERSEDED
}
