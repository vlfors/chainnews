package dev.vlfors.chainnews.events.internal.application.extraction;

/**
 * Optional literal expression in the source that denotes an event.
 */
public record TriggerDraft(String text, String segmentId) {}
