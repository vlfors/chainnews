package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegment;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractedArticleDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRolePatchDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairRequest;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaimDraft;

import java.util.List;
import java.util.Objects;

/**
 * Technology-independent boundary for an event mention extractor.
 */
public interface EventExtractor {

    EventExtractorMetadata metadata();

    default String version() {
        return metadata().adapterVersion();
    }

    default String schemaVersion() {
        return metadata().schemaVersion();
    }

    /** Extracts untrusted event mention drafts. Current adapters return no relation claims here. */
    ExtractedArticleDraft extract(ArticleForExtraction article, List<ArticleSegment> segments);

    /** A separately metered structural retry; default adapters preserve their previous behavior. */
    default ExtractedArticleDraft extractStructuralRepair(ArticleForExtraction article, List<ArticleSegment> segments) {
        return extract(article, segments);
    }

    /** @deprecated REL-119 uses the same coverage audit for empty and non-empty first results. */
    @Deprecated
    default boolean emptyResultRecoveryEnabled() {
        return false;
    }

    /**
     * Rechecks an apparently empty article with a provider-neutral recovery prompt. Implementations must not
     * invent events; the caller applies the same trust-boundary validation as for the first response.
     */
    @Deprecated
    default ExtractedArticleDraft extractAfterEmptyResult(ArticleForExtraction article, List<ArticleSegment> segments) {
        return extract(article, segments);
    }

    /** Whether one bounded pass may recover event mentions omitted from a non-empty first response. */
    default boolean mentionCoveragePassEnabled() {
        return false;
    }

    /**
     * Re-reads the article for event mentions missing from {@code extracted}. Implementations return only
     * additional mention drafts; the caller deduplicates and applies the ordinary trust-boundary validation.
     */
    default ExtractedArticleDraft extractMissingMentions(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> extracted) {
        return ExtractedArticleDraft.mentionsOnly(List.of());
    }

    /** Whether one bounded pass may recover event mentions needed as endpoints of explicit causal claims. */
    default boolean causalEndpointRecoveryEnabled() {
        return false;
    }

    /**
     * Re-reads the article only for explicit cause/effect events that are absent from {@code extracted}.
     * Implementations return mention drafts, never relation claims; the caller applies the ordinary
     * classification, deduplication, grounding and required-role trust boundaries.
     */
    default ExtractedArticleDraft recoverCausalEndpoints(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> extracted) {
        return ExtractedArticleDraft.mentionsOnly(List.of());
    }

    /**
     * Asks the extractor once for identity arguments that the first response
     * omitted. The returned patches are untrusted and validated by the caller.
     *
     * @param extracted the validated first response, indexed by mention
     * @param requests the incomplete mentions and only their missing roles
     * @throws EventExtractionCallException when the model call fails
     * @throws EventExtractionResponseException when the response is invalid
     */
    List<RequiredRolePatchDraft> repairRequiredRoles(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> extracted,
            List<RequiredRoleRepairRequest> requests);

    /** Repair patches with the provider-reported usage of the repair call (REL-32); null usage when unknown. */
    record RepairResponse(List<RequiredRolePatchDraft> patches, ModelTokenUsage usage) {
        public RepairResponse {
            patches = List.copyOf(Objects.requireNonNull(patches, "patches must not be null"));
        }
    }

    /** Same as {@link #repairRequiredRoles}, also reporting token usage; adapters without usage keep the default. */
    default RepairResponse repairRequiredRolesWithUsage(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> extracted,
            List<RequiredRoleRepairRequest> requests) {
        return new RepairResponse(repairRequiredRoles(article, segments, extracted, requests), null);
    }

    /**
     * REL-77: a separate call that only asks whether the author presents one already extracted mention
     * as the explanation of another. Causal endpoint recovery, when enabled, runs before this call.
     */
    default boolean propositionPassEnabled() {
        return false;
    }

    default ExtractedArticleDraft extractPropositions(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> mentions) {
        return new ExtractedArticleDraft(List.of(), List.of(), null);
    }

    /** Whether one bounded completeness retry may return only propositions omitted by the first pass. */
    default boolean propositionCompletenessRepairEnabled() {
        return false;
    }

    default ExtractedArticleDraft repairPropositionCompleteness(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> mentions,
            List<RelationClaimDraft> alreadyExtracted) {
        return new ExtractedArticleDraft(List.of(), List.of(), null);
    }
}
