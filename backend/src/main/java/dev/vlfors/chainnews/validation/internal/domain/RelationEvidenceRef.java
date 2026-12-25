package dev.vlfors.chainnews.validation.internal.domain;

import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions.AssertionMode;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions.Position;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions.Role;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions.Strength;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions.TargetKind;

import java.util.Objects;
import java.util.UUID;

/**
 * Resolved reference to one evidence item; no article text. Unresolved references keep their
 * claimed id and a non-resolved status instead of being dropped. Article, mention, publisher and
 * provenance are present only when the catalog contained the item.
 */
public record RelationEvidenceRef(
        UUID hypothesisId,
        UUID analysisId,
        String evidenceId,
        UUID eventId,
        UUID articleId,
        UUID mentionId,
        String publisherKey,
        String provenanceFingerprint,
        Role evidenceRole,
        Position position,
        TargetKind targetKind,
        String targetRef,
        AssertionMode assertionMode,
        Strength strength,
        ResolutionStatus resolutionStatus) {
    public RelationEvidenceRef {
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        Objects.requireNonNull(analysisId, "analysisId must not be null");
        Objects.requireNonNull(evidenceId, "evidenceId must not be null");
        Objects.requireNonNull(evidenceRole, "evidenceRole must not be null");
        Objects.requireNonNull(position, "position must not be null");
        Objects.requireNonNull(targetKind, "targetKind must not be null");
        Objects.requireNonNull(targetRef, "targetRef must not be null");
        Objects.requireNonNull(assertionMode, "assertionMode must not be null");
        Objects.requireNonNull(strength, "strength must not be null");
        Objects.requireNonNull(resolutionStatus, "resolutionStatus must not be null");
    }

    /** {@code (analysisId, evidenceId, role, position, targetKind, targetRef)} without the analysis. */
    public String key() {
        return String.join("|", evidenceId, evidenceRole.name(), position.name(), targetKind.name(), targetRef);
    }

    public boolean supports() {
        return position == Position.SUPPORTS;
    }

    public boolean counter() {
        return position == Position.WEAKENS || position == Position.CONTRADICTS;
    }

    public boolean resolved() {
        return resolutionStatus.resolved();
    }

    /** Strict relation-level explicit causal claim required for automatic acceptance. */
    public boolean explicitRelationClaim() {
        return resolutionStatus == ResolutionStatus.RESOLVED_EXACT
                && targetKind == TargetKind.RELATION
                && evidenceRole == Role.EXPLICIT_CAUSAL_CLAIM
                && assertionMode == AssertionMode.EXPLICIT
                && position == Position.SUPPORTS
                && strength.material();
    }
}
