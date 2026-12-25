package dev.vlfors.chainnews.events.internal.application.extraction;

/**
 * Untrusted repair argument with the exact quote that supports it.
 */
public record RequiredRoleArgumentDraft(EventArgumentRole role, String value, String segmentId, String quote) {}
