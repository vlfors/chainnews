package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.List;
import java.util.Objects;

/**
 * Structured, secret-free audit of the required-role repair for one article.
 *
 * <p>{@code error} never contains provider payloads, API keys or request
 * headers: provider failures record only the exception type.</p>
 */
public record RequiredRoleRepairDiagnostics(
        String repairVersion,
        RequiredRoleRepairStatus status,
        int providerCalls,
        int acceptedPatches,
        int rejectedPatches,
        String error,
        List<RequiredRoleRepairMentionResult> mentions) {

    public RequiredRoleRepairDiagnostics {
        Objects.requireNonNull(repairVersion, "repairVersion must not be null");
        if (repairVersion.isBlank()) {
            throw new IllegalArgumentException("repairVersion must not be blank");
        }
        Objects.requireNonNull(status, "status must not be null");
        if (providerCalls < 0 || providerCalls > 1) {
            throw new IllegalArgumentException("at most one repair call is allowed per article");
        }
        if (acceptedPatches < 0 || rejectedPatches < 0) {
            throw new IllegalArgumentException("patch counts must not be negative");
        }
        mentions = List.copyOf(Objects.requireNonNull(mentions, "mentions must not be null"));
        if ((status == RequiredRoleRepairStatus.NOT_REQUIRED) != mentions.isEmpty()) {
            throw new IllegalArgumentException("NOT_REQUIRED is valid only without incomplete mentions");
        }
        if ((status == RequiredRoleRepairStatus.NOT_REQUIRED) != (providerCalls == 0)) {
            throw new IllegalArgumentException("a repair call is made exactly when repair is required");
        }
    }

    public static RequiredRoleRepairDiagnostics notRequired(String repairVersion) {
        return new RequiredRoleRepairDiagnostics(
                repairVersion, RequiredRoleRepairStatus.NOT_REQUIRED, 0, 0, 0, null, List.of());
    }
}
