package dev.vlfors.chainnews.events.internal.application.extraction;

import dev.vlfors.chainnews.events.internal.application.port.ModelTokenUsage;

import java.util.List;
import java.util.Objects;

/**
 * Untrusted extractor output for one article: event mention drafts, relation claim drafts and the provider-reported
 * token usage of the call ({@code null} when unknown, REL-32).
 */
public record ExtractedArticleDraft(
        List<EventMentionDraft> mentions,
        List<RelationClaimDraft> relationClaims,
        ModelTokenUsage usage,
        List<CoverageLedgerEntryDraft> coverageLedger,
        List<EpisodeReferenceDraft> episodeReferences) {

    public ExtractedArticleDraft(List<EventMentionDraft> mentions, List<RelationClaimDraft> relationClaims) {
        this(mentions, relationClaims, null, List.of());
    }

    public ExtractedArticleDraft(
            List<EventMentionDraft> mentions, List<RelationClaimDraft> relationClaims, ModelTokenUsage usage) {
        this(mentions, relationClaims, usage, List.of());
    }

    public ExtractedArticleDraft(
            List<EventMentionDraft> mentions,
            List<RelationClaimDraft> relationClaims,
            ModelTokenUsage usage,
            List<CoverageLedgerEntryDraft> coverageLedger) {
        this(mentions, relationClaims, usage, coverageLedger, List.of());
    }

    public ExtractedArticleDraft {
        mentions = List.copyOf(Objects.requireNonNull(mentions, "mentions must not be null"));
        relationClaims = List.copyOf(Objects.requireNonNull(relationClaims, "relationClaims must not be null"));
        coverageLedger = List.copyOf(Objects.requireNonNull(coverageLedger, "coverageLedger must not be null"));
        episodeReferences =
                List.copyOf(Objects.requireNonNull(episodeReferences, "episodeReferences must not be null"));
    }

    public ExtractedArticleDraft withUsage(ModelTokenUsage actualUsage) {
        return new ExtractedArticleDraft(mentions, relationClaims, actualUsage, coverageLedger, episodeReferences);
    }

    public ExtractedArticleDraft withoutRelationClaims() {
        return new ExtractedArticleDraft(mentions, List.of(), usage, coverageLedger, episodeReferences);
    }

    /** Output of an extractor that returns no relation claims. */
    public static ExtractedArticleDraft mentionsOnly(List<EventMentionDraft> mentions) {
        return new ExtractedArticleDraft(mentions, List.of());
    }
}
