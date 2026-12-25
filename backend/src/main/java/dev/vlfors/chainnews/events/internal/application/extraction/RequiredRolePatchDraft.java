package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.List;

/**
 * Untrusted extractor proposal that adds missing identity arguments to one
 * previously extracted mention.
 */
public record RequiredRolePatchDraft(int mentionIndex, List<RequiredRoleArgumentDraft> arguments) {
    public RequiredRolePatchDraft {
        arguments = arguments == null ? null : List.copyOf(arguments);
    }
}
