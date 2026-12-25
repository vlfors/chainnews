package dev.vlfors.chainnews.causality.internal.domain;

import java.util.Objects;

/**
 * Untrusted typed binding of one evidence item to the relation, a mechanism step or an Event.
 * Role, position, target, assertion mode and strength are independent dimensions; the role never
 * implies a position. Links are the only authoritative evidence-to-target binding.
 */
public record EvidenceLink(
        String evidenceId,
        Role evidenceRole,
        Position position,
        TargetKind targetKind,
        String targetRef,
        AssertionMode assertionMode,
        Strength strength,
        String rationale) {
    public static final String RELATION_REF = "RELATION";

    public enum Role {
        EXPLICIT_CAUSAL_CLAIM,
        MECHANISM_STATEMENT,
        TEMPORAL_STATEMENT,
        ALTERNATIVE_CAUSE,
        CONTEXT_ONLY
    }

    public enum Position {
        SUPPORTS,
        WEAKENS,
        CONTRADICTS,
        CONTEXT_ONLY
    }

    public enum TargetKind {
        RELATION,
        MECHANISM_STEP,
        EVENT
    }

    public enum AssertionMode {
        EXPLICIT,
        IMPLICIT,
        INFERRED
    }

    public enum Strength {
        WEAK,
        MODERATE,
        STRONG
    }

    public EvidenceLink {
        Objects.requireNonNull(evidenceId, "evidenceId must not be null");
        Objects.requireNonNull(evidenceRole, "evidenceRole must not be null");
        Objects.requireNonNull(position, "position must not be null");
        Objects.requireNonNull(targetKind, "targetKind must not be null");
        Objects.requireNonNull(targetRef, "targetRef must not be null");
        Objects.requireNonNull(assertionMode, "assertionMode must not be null");
        Objects.requireNonNull(strength, "strength must not be null");
        Objects.requireNonNull(rationale, "rationale must not be null");
    }

    /** Deduplication key of a directed reference. */
    public String key() {
        return String.join("|", evidenceId, evidenceRole.name(), position.name(), targetKind.name(), targetRef);
    }

    public boolean counter() {
        return position == Position.WEAKENS || position == Position.CONTRADICTS;
    }

    public EvidenceLink withEvidenceId(String id) {
        return new EvidenceLink(id, evidenceRole, position, targetKind, targetRef, assertionMode, strength, rationale);
    }
}
