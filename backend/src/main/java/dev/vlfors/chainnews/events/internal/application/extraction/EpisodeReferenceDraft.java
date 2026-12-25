package dev.vlfors.chainnews.events.internal.application.extraction;

/** Untrusted proposal that two mentions in one extraction response describe the same occurrence. */
public record EpisodeReferenceDraft(int mentionIndex, int anchorIndex, String referenceQuote, String anchorQuote) {}
