package dev.vlfors.chainnews.events.internal.application.extraction;

import dev.vlfors.chainnews.events.internal.application.port.EventExtractionCallException;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractorMetadata;
import dev.vlfors.chainnews.events.internal.application.port.ModelTokenUsage;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Scripted test double. It performs no language-model or network calls.
 */
final class FakeEventExtractor implements EventExtractor {

    static final String VERSION = "fake-event-extractor-v1";
    static final String PROMPT_VERSION = "fake-event-extraction-prompt-v1";
    static final String SCHEMA_VERSION = "event-extraction-response-v1";
    static final String MODEL = "fake-model-v1";
    static final String REPAIR_VERSION = "fake-required-role-repair-v1";

    private static final EventExtractorMetadata METADATA =
            new EventExtractorMetadata(VERSION, PROMPT_VERSION, SCHEMA_VERSION, MODEL, REPAIR_VERSION);

    private final List<EventMentionDraft> scriptedMentions;
    private final Supplier<List<RequiredRolePatchDraft>> scriptedRepair;
    private List<RelationClaimDraft> scriptedClaims = List.of();
    private boolean propositionPass;
    private boolean propositionFails;
    private List<RelationClaimDraft> propositionClaims = List.of();
    private List<EventMentionDraft> receivedPropositionMentions = List.of();
    private int propositionCalls;
    private boolean propositionCompletenessRepair;
    private List<RelationClaimDraft> propositionCompletenessClaims = List.of();
    private List<RelationClaimDraft> receivedCompletenessClaims = List.of();
    private int propositionCompletenessCalls;
    private ArticleForExtraction receivedArticle;
    private List<ArticleSegment> receivedSegments;
    private List<RequiredRoleRepairRequest> receivedRepairRequests;
    private int repairCalls;
    private int extractCalls;
    private List<EventMentionDraft> emptyRecoveryMentions;
    private List<EventMentionDraft> coverageMentions;
    private boolean coverageFails;
    private int coverageCalls;
    private List<EventMentionDraft> causalEndpointMentions;
    private boolean causalEndpointRecoveryFails;
    private int causalEndpointRecoveryCalls;
    private List<EventMentionDraft> receivedCausalEndpointMentions = List.of();

    int extractCalls() {
        return extractCalls;
    }

    private ModelTokenUsage extractUsage;
    private ModelTokenUsage repairUsage;

    FakeEventExtractor withUsage(ModelTokenUsage extract, ModelTokenUsage repair) {
        this.extractUsage = extract;
        this.repairUsage = repair;
        return this;
    }

    FakeEventExtractor withEmptyRecovery(List<EventMentionDraft> mentions) {
        this.emptyRecoveryMentions = List.copyOf(mentions);
        return this;
    }

    FakeEventExtractor withCoveragePass(List<EventMentionDraft> mentions) {
        this.coverageMentions = List.copyOf(mentions);
        return this;
    }

    FakeEventExtractor failingCoveragePass() {
        this.coverageMentions = List.of();
        this.coverageFails = true;
        return this;
    }

    int coverageCalls() {
        return coverageCalls;
    }

    FakeEventExtractor withCausalEndpointRecovery(List<EventMentionDraft> mentions) {
        this.causalEndpointMentions = List.copyOf(mentions);
        return this;
    }

    FakeEventExtractor failingCausalEndpointRecovery() {
        this.causalEndpointMentions = List.of();
        this.causalEndpointRecoveryFails = true;
        return this;
    }

    int causalEndpointRecoveryCalls() {
        return causalEndpointRecoveryCalls;
    }

    List<EventMentionDraft> receivedCausalEndpointMentions() {
        return receivedCausalEndpointMentions;
    }

    FakeEventExtractor(List<EventMentionDraft> scriptedMentions) {
        this(scriptedMentions, () -> {
            throw new AssertionError("repair was not expected");
        });
    }

    FakeEventExtractor(
            List<EventMentionDraft> scriptedMentions, Supplier<List<RequiredRolePatchDraft>> scriptedRepair) {
        this.scriptedMentions =
                List.copyOf(Objects.requireNonNull(scriptedMentions, "scriptedMentions must not be null"));
        this.scriptedRepair = Objects.requireNonNull(scriptedRepair, "scriptedRepair must not be null");
    }

    @Override
    public EventExtractorMetadata metadata() {
        return METADATA;
    }

    /** Scripts the relation claims returned next to the mentions. */
    FakeEventExtractor withClaims(List<RelationClaimDraft> claims) {
        this.scriptedClaims = List.copyOf(claims);
        return this;
    }

    FakeEventExtractor withPropositionPass(List<RelationClaimDraft> claims) {
        this.propositionPass = true;
        this.propositionClaims = List.copyOf(claims);
        return this;
    }

    FakeEventExtractor failingPropositionPass() {
        this.propositionPass = true;
        this.propositionFails = true;
        return this;
    }

    int propositionCalls() {
        return propositionCalls;
    }

    FakeEventExtractor withPropositionCompletenessRepair(List<RelationClaimDraft> claims) {
        this.propositionCompletenessRepair = true;
        this.propositionCompletenessClaims = List.copyOf(claims);
        return this;
    }

    int propositionCompletenessCalls() {
        return propositionCompletenessCalls;
    }

    List<RelationClaimDraft> receivedCompletenessClaims() {
        return receivedCompletenessClaims;
    }

    List<EventMentionDraft> receivedPropositionMentions() {
        return receivedPropositionMentions;
    }

    @Override
    public boolean propositionPassEnabled() {
        return propositionPass;
    }

    @Override
    public ExtractedArticleDraft extractPropositions(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> mentions) {
        propositionCalls++;
        receivedPropositionMentions = List.copyOf(mentions);
        if (propositionFails) {
            throw new EventExtractionCallException(new IllegalStateException("proposition pass failed"));
        }
        return new ExtractedArticleDraft(List.of(), propositionClaims, null);
    }

    @Override
    public boolean propositionCompletenessRepairEnabled() {
        return propositionCompletenessRepair;
    }

    @Override
    public ExtractedArticleDraft repairPropositionCompleteness(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> mentions,
            List<RelationClaimDraft> alreadyExtracted) {
        propositionCompletenessCalls++;
        receivedCompletenessClaims = List.copyOf(alreadyExtracted);
        return new ExtractedArticleDraft(List.of(), propositionCompletenessClaims, null);
    }

    @Override
    public ExtractedArticleDraft extract(ArticleForExtraction article, List<ArticleSegment> segments) {
        receivedArticle = Objects.requireNonNull(article, "article must not be null");
        receivedSegments = List.copyOf(Objects.requireNonNull(segments, "segments must not be null"));
        extractCalls++;
        return new ExtractedArticleDraft(scriptedMentions, scriptedClaims, extractUsage);
    }

    @Override
    public boolean emptyResultRecoveryEnabled() {
        return emptyRecoveryMentions != null;
    }

    @Override
    public ExtractedArticleDraft extractAfterEmptyResult(ArticleForExtraction article, List<ArticleSegment> segments) {
        receivedArticle = Objects.requireNonNull(article, "article must not be null");
        receivedSegments = List.copyOf(Objects.requireNonNull(segments, "segments must not be null"));
        extractCalls++;
        return new ExtractedArticleDraft(emptyRecoveryMentions, List.of(), extractUsage);
    }

    @Override
    public boolean mentionCoveragePassEnabled() {
        return coverageMentions != null;
    }

    @Override
    public ExtractedArticleDraft extractMissingMentions(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> extracted) {
        coverageCalls++;
        if (coverageFails) {
            throw new EventExtractionCallException(new IllegalStateException("coverage pass failed"));
        }
        return new ExtractedArticleDraft(coverageMentions, List.of(), extractUsage);
    }

    @Override
    public boolean causalEndpointRecoveryEnabled() {
        return causalEndpointMentions != null;
    }

    @Override
    public ExtractedArticleDraft recoverCausalEndpoints(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> extracted) {
        causalEndpointRecoveryCalls++;
        receivedCausalEndpointMentions = List.copyOf(extracted);
        if (causalEndpointRecoveryFails) {
            throw new EventExtractionCallException(new IllegalStateException("causal endpoint recovery failed"));
        }
        return new ExtractedArticleDraft(causalEndpointMentions, List.of(), extractUsage);
    }

    @Override
    public List<RequiredRolePatchDraft> repairRequiredRoles(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> extracted,
            List<RequiredRoleRepairRequest> requests) {
        repairCalls++;
        receivedRepairRequests = List.copyOf(requests);
        return scriptedRepair.get();
    }

    @Override
    public RepairResponse repairRequiredRolesWithUsage(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> extracted,
            List<RequiredRoleRepairRequest> requests) {
        return new RepairResponse(repairRequiredRoles(article, segments, extracted, requests), repairUsage);
    }

    ArticleForExtraction receivedArticle() {
        return receivedArticle;
    }

    List<ArticleSegment> receivedSegments() {
        return receivedSegments;
    }

    List<RequiredRoleRepairRequest> receivedRepairRequests() {
        return receivedRepairRequests;
    }

    int repairCalls() {
        return repairCalls;
    }
}
