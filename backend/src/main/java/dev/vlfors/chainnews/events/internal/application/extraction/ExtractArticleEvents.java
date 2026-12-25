package dev.vlfors.chainnews.events.internal.application.extraction;

import dev.vlfors.chainnews.events.internal.application.port.EventExtractionCallException;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractionException;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractionResponseException;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import dev.vlfors.chainnews.events.internal.application.port.ModelTokenUsage;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractorMetadata;
import dev.vlfors.chainnews.events.internal.application.classification.EventMentionDraftClassifier;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Coordinates deterministic segmentation, extraction and trust-boundary
 * validation for one article.
 *
 * <p>A draft that fails validation is rejected on its own and recorded in
 * {@link ExtractionResult#rejectedMentions()}; valid mentions of the same
 * article are kept.</p>
 *
 * <p>When a validated mention lacks identity roles required for automatic
 * resolution, the extractor is asked exactly once per article to supply them.
 * A failed or invalid repair never discards the validated first result.</p>
 */
public final class ExtractArticleEvents {

    private final ArticleSegmenter segmenter;
    private final EventExtractor extractor;
    private final EventMentionDraftConverter converter;
    private final RequiredIdentityRoleCompletenessChecker completenessChecker;
    private final RequiredRolePatchMerger patchMerger;
    private final RelationClaimValidator claimValidator = new RelationClaimValidator();
    private final RelationPropositionValidator propositionValidator = new RelationPropositionValidator();
    private final boolean propositionsV2;
    private final EventMentionDraftClassifier classifier = new EventMentionDraftClassifier();
    private final EpisodeContextGrounding episodeGrounding = new EpisodeContextGrounding();

    public ExtractArticleEvents(
            ArticleSegmenter segmenter, EventExtractor extractor, EventMentionDraftConverter converter) {
        this(segmenter, extractor, converter, false);
    }

    public ExtractArticleEvents(
            ArticleSegmenter segmenter,
            EventExtractor extractor,
            EventMentionDraftConverter converter,
            boolean propositionsV2) {
        this.segmenter = Objects.requireNonNull(segmenter, "segmenter must not be null");
        this.extractor = Objects.requireNonNull(extractor, "extractor must not be null");
        this.converter = Objects.requireNonNull(converter, "converter must not be null");
        this.completenessChecker = new RequiredIdentityRoleCompletenessChecker();
        this.patchMerger = new RequiredRolePatchMerger(new EventTypeRolePolicy(), converter, completenessChecker);
        this.propositionsV2 = propositionsV2;
    }

    public ExtractionResult execute(ArticleForExtraction article) {
        Objects.requireNonNull(article, "article must not be null");
        var segments = segmenter.segment(article);
        var metadata = Objects.requireNonNull(extractor.metadata(), "extractor metadata must not be null");
        var extracted =
                Objects.requireNonNull(extractor.extract(article, segments), "extractor result must not be null");
        var usage = extracted.usage();
        var modelCalls = 1;
        converter.verifySegments(article, segments);
        var drafts = prepareMentions(extracted, segments);
        var conversion = convert(article, segments, drafts);
        var coverageFailed = false;
        var endpointRecoveryFailed = false;
        var coverageAudit = CoverageAudit.notRun();

        if (extractor.mentionCoveragePassEnabled()) {
            try {
                var coverage = Objects.requireNonNull(
                        extractor.extractMissingMentions(article, segments, drafts),
                        "mention coverage audit returned null");
                usage = ModelTokenUsage.plus(usage, coverage.usage());
                modelCalls++;
                drafts = mergeMentionDrafts(drafts, prepareMentions(coverage, segments));
                conversion = convert(article, segments, drafts);
                coverageAudit = CoverageAudit.validate(coverage.coverageLedger(), segments);
            } catch (EventExtractionException failed) {
                modelCalls++;
                coverageFailed = true;
                coverageAudit = CoverageAudit.unavailable("COVERAGE_CALL_FAILED");
            }
        } else if (drafts.isEmpty() && extractor.emptyResultRecoveryEnabled()) {
            // Compatibility for replay adapters predating the unified REL-119 audit.
            try {
                var recovered = Objects.requireNonNull(
                        extractor.extractAfterEmptyResult(article, segments), "empty-result recovery returned null");
                usage = ModelTokenUsage.plus(usage, recovered.usage());
                modelCalls++;
                drafts = prepareMentions(recovered, segments);
                conversion = convert(article, segments, drafts);
            } catch (EventExtractionException failed) {
                modelCalls++;
            }
        }

        if (propositionsV2 && extractor.causalEndpointRecoveryEnabled()) {
            try {
                var recovered = Objects.requireNonNull(
                        extractor.recoverCausalEndpoints(article, segments, drafts),
                        "causal endpoint recovery returned null");
                usage = ModelTokenUsage.plus(usage, recovered.usage());
                modelCalls++;
                drafts = mergeMentionDrafts(drafts, prepareMentions(recovered, segments));
                conversion = convert(article, segments, drafts);
            } catch (EventExtractionException failed) {
                modelCalls++;
                endpointRecoveryFailed = true;
            }
        }

        var requests = repairRequests(drafts, conversion);
        var repair = RequiredRoleRepairDiagnostics.notRequired(metadata.repairVersion());
        // Repair patches arguments of existing drafts and never reorders them, so claim indexes stay valid.
        var propositionMentions = drafts;
        if (!requests.isEmpty()) {
            var outcome = repair(article, segments, drafts, requests, metadata);
            repair = outcome.diagnostics();
            usage = ModelTokenUsage.plus(usage, outcome.usage());
            modelCalls++;
            if (outcome.diagnostics().acceptedPatches() > 0) {
                conversion = convert(article, segments, outcome.drafts());
                propositionMentions = outcome.drafts();
            }
        }
        var claimDrafts = extracted.relationClaims();
        var decodedPropositionDrafts = new ArrayList<RelationClaimDraft>(claimDrafts);
        var claims = validateClaims(claimDrafts, propositionMentions, conversion, segments);
        var acceptedPropositionDrafts = new ArrayList<>(acceptedDrafts(claimDrafts, claims));
        var funnel = PropositionFunnel.of(0, claimDrafts.size(), claimDrafts, claims);
        if (coverageFailed) funnel = PropositionFunnel.noted(funnel, "MENTION_COVERAGE_PASS_FAILED");
        if (endpointRecoveryFailed) funnel = PropositionFunnel.noted(funnel, "CAUSAL_ENDPOINT_RECOVERY_FAILED");
        if (propositionsV2
                && claims.rejected().stream()
                        .anyMatch(item -> PropositionRepairPolicy.structuralRepair(item.reason()))) {
            try {
                var repaired = extractor.extractStructuralRepair(article, segments);
                if (repaired == null) {
                    throw new EventExtractionCallException(
                            new IllegalStateException("proposition repair returned null"));
                }
                usage = ModelTokenUsage.plus(usage, repaired.usage());
                modelCalls++;
                var repairedMentions = prepareMentions(repaired, segments);
                var repairedConversion = convert(article, segments, repairedMentions);
                var repairedClaims =
                        validateClaims(repaired.relationClaims(), repairedMentions, repairedConversion, segments);
                if (repairedClaims.rejected().stream()
                        .noneMatch(item -> PropositionRepairPolicy.structuralRepair(item.reason()))) {
                    conversion = repairedConversion;
                    claims = repairedClaims;
                    claimDrafts = repaired.relationClaims();
                    decodedPropositionDrafts = new ArrayList<>(claimDrafts);
                    acceptedPropositionDrafts = new ArrayList<>(acceptedDrafts(claimDrafts, repairedClaims));
                    propositionMentions = repairedMentions;
                    funnel = PropositionFunnel.audited(
                            funnel, PropositionFunnel.of(0, claimDrafts.size(), claimDrafts, claims));
                }
            } catch (EventExtractionException failed) {
                // The first validated mentions and claims stay. A repair call is optional.
            }
        }
        if (propositionsV2
                && extractor.propositionPassEnabled()
                && conversion.mentions().size() >= 2) {
            try {
                var pass = Objects.requireNonNull(
                        extractor.extractPropositions(article, segments, propositionMentions),
                        "proposition pass returned null");
                usage = ModelTokenUsage.plus(usage, pass.usage());
                modelCalls++;
                var passClaims = propositionValidator.validate(
                        pass.relationClaims(), conversion.mentionIndexByDraft(), segments, propositionMentions);
                claims = mergePropositions(claims, passClaims);
                acceptedPropositionDrafts.addAll(acceptedDrafts(pass.relationClaims(), passClaims));
                var decoded = new ArrayList<RelationClaimDraft>(claimDrafts);
                decoded.addAll(pass.relationClaims());
                decodedPropositionDrafts = decoded;
                funnel = PropositionFunnel.audited(
                        funnel, PropositionFunnel.of(funnel.expected(), decoded.size(), decoded, claims));
            } catch (EventExtractionException failed) {
                // The first validated mentions and claims stay. The failed call is still counted.
                modelCalls++;
                funnel = PropositionFunnel.noted(funnel, "PROPOSITION_PASS_FAILED");
            }
        }
        if (propositionsV2
                && extractor.propositionCompletenessRepairEnabled()
                && conversion.mentions().size() >= 2
                && PropositionCompletenessPolicy.needsRepairFromAccepted(
                        article, propositionMentions, conversion.mentionIndexByDraft(), claims.claims())) {
            try {
                var repaired = Objects.requireNonNull(
                        extractor.repairPropositionCompleteness(
                                article, segments, propositionMentions, acceptedPropositionDrafts),
                        "proposition completeness repair returned null");
                usage = ModelTokenUsage.plus(usage, repaired.usage());
                modelCalls++;
                var repairedClaims = propositionValidator.validate(
                        repaired.relationClaims(), conversion.mentionIndexByDraft(), segments, propositionMentions);
                claims = mergePropositions(claims, repairedClaims);
                acceptedPropositionDrafts.addAll(acceptedDrafts(repaired.relationClaims(), repairedClaims));
                decodedPropositionDrafts.addAll(repaired.relationClaims());
                funnel = PropositionFunnel.audited(
                        funnel,
                        PropositionFunnel.of(
                                funnel.expected(), decodedPropositionDrafts.size(), decodedPropositionDrafts, claims));
            } catch (EventExtractionException failed) {
                modelCalls++;
                funnel = PropositionFunnel.noted(funnel, "PROPOSITION_COMPLETENESS_REPAIR_FAILED");
            }
        }

        return new ExtractionResult(
                article.articleId(),
                article.contentHash(),
                ArticleSegmenter.VERSION,
                metadata.adapterVersion(),
                metadata.promptVersion(),
                metadata.schemaVersion(),
                metadata.model(),
                segments,
                conversion.mentions(),
                repair,
                conversion.rejected(),
                claims.claims(),
                claims.rejected(),
                usage,
                modelCalls,
                funnel,
                coverageAudit);
    }

    private static RelationClaimValidator.Outcome mergePropositions(
            RelationClaimValidator.Outcome first, RelationClaimValidator.Outcome second) {
        var claims = new ArrayList<>(first.claims());
        var seen = new HashSet<>(first.claims());
        for (var claim : second.claims()) {
            if (seen.add(claim)) claims.add(claim);
        }
        var rejected = new ArrayList<>(first.rejected());
        rejected.addAll(second.rejected());
        return new RelationClaimValidator.Outcome(claims, rejected);
    }

    private static List<RelationClaimDraft> acceptedDrafts(
            List<RelationClaimDraft> drafts, RelationClaimValidator.Outcome outcome) {
        var rejected = outcome.rejected().stream()
                .map(RejectedRelationClaim::claimIndex)
                .collect(Collectors.toSet());
        var accepted = new ArrayList<RelationClaimDraft>();
        for (var index = 0; index < drafts.size(); index++) {
            if (!rejected.contains(index)) accepted.add(drafts.get(index));
        }
        return List.copyOf(accepted);
    }

    private List<EventMentionDraft> prepareMentions(ExtractedArticleDraft extracted, List<ArticleSegment> segments) {
        var classified = extracted.mentions().stream().map(classifier::classify).toList();
        return episodeGrounding.apply(classified, extracted.episodeReferences(), segments);
    }

    /** Keeps first-pass indexes stable and appends only structurally new mention drafts. */
    private static List<EventMentionDraft> mergeMentionDrafts(
            List<EventMentionDraft> first, List<EventMentionDraft> additional) {
        var merged = new ArrayList<EventMentionDraft>(first);
        var seen = new HashSet<String>();
        first.forEach(item -> seen.add(mentionKey(item)));
        for (var item : additional) {
            var key = mentionKey(item);
            if (seen.contains(key)) continue;
            var replaced = false;
            for (var index = 0; index < merged.size(); index++) {
                var existing = merged.get(index);
                var preferred = EventMentionDraftMergePolicy.preferPlannedContent(existing, item);
                if (preferred.isEmpty()) continue;
                seen.remove(mentionKey(existing));
                merged.set(index, preferred.get());
                seen.add(mentionKey(preferred.get()));
                replaced = true;
                break;
            }
            if (!replaced && seen.add(key)) merged.add(item);
        }
        return List.copyOf(merged);
    }

    private static String mentionKey(EventMentionDraft mention) {
        var statement = mention.statement() == null
                ? ""
                : mention.statement().strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        var evidence = mention.evidence() == null
                ? ""
                : mention.evidence().stream()
                        .map(item ->
                                item.segmentId() == null ? "" : item.segmentId().strip())
                        .sorted()
                        .collect(Collectors.joining(","));
        return statement + "|" + evidence;
    }

    private RelationClaimValidator.Outcome validateClaims(
            List<RelationClaimDraft> drafts,
            List<EventMentionDraft> mentionDrafts,
            Conversion conversion,
            List<ArticleSegment> segments) {
        return propositionsV2
                ? propositionValidator.validate(drafts, conversion.mentionIndexByDraft(), segments, mentionDrafts)
                : claimValidator.validate(drafts, conversion.mentionIndexByDraft(), segments);
    }

    /**
     * Converts each draft independently: a draft that fails the trust
     * boundary is rejected and audited without discarding the valid mentions
     * of the same article.
     */
    private Conversion convert(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> drafts) {
        var mentions = new ArrayList<EventMention>();
        var rejected = new ArrayList<RejectedEventMention>();
        var mentionIndexByDraft = new HashMap<Integer, Integer>();
        for (var index = 0; index < drafts.size(); index++) {
            var draft = drafts.get(index);
            try {
                mentions.add(converter.convert(article, segments, draft));
                mentionIndexByDraft.put(index, mentions.size() - 1);
            } catch (IllegalArgumentException exception) {
                rejected.add(new RejectedEventMention(index, draft.type(), exception.getMessage()));
            }
        }
        return new Conversion(List.copyOf(mentions), List.copyOf(rejected), Map.copyOf(mentionIndexByDraft));
    }

    private List<RequiredRoleRepairRequest> repairRequests(List<EventMentionDraft> drafts, Conversion conversion) {
        var rejectedIndexes = conversion.rejected().stream()
                .map(RejectedEventMention::draftIndex)
                .collect(Collectors.toSet());
        var result = new ArrayList<RequiredRoleRepairRequest>();
        for (var index = 0; index < drafts.size(); index++) {
            if (rejectedIndexes.contains(index)) {
                continue;
            }
            var draft = drafts.get(index);
            if (draft.type() == null) {
                continue;
            }
            var completeness = completenessChecker.check(draft);
            if (!completeness.complete()) {
                result.add(new RequiredRoleRepairRequest(index, draft.type(), completeness));
            }
        }
        return List.copyOf(result);
    }

    private RepairOutcome repair(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> drafts,
            List<RequiredRoleRepairRequest> requests,
            EventExtractorMetadata metadata) {
        List<RequiredRolePatchDraft> patches;
        ModelTokenUsage usage;
        try {
            var response = Objects.requireNonNull(
                    extractor.repairRequiredRolesWithUsage(article, segments, drafts, requests),
                    "repair result must not be null");
            patches = response.patches();
            usage = response.usage();
        } catch (EventExtractionCallException exception) {
            return unchanged(
                    drafts,
                    requests,
                    metadata,
                    RequiredRoleRepairStatus.PROVIDER_FAILED,
                    "provider call failed: " + causeType(exception));
        } catch (EventExtractionResponseException exception) {
            return unchanged(
                    drafts, requests, metadata, RequiredRoleRepairStatus.INVALID_RESPONSE, exception.getMessage());
        }

        var merge = patchMerger.merge(article, segments, drafts, requests, patches);
        RequiredRoleRepairStatus status;
        if (merge.acceptedPatches() > 0) {
            status = RequiredRoleRepairStatus.APPLIED;
        } else if (merge.rejectedPatches() > 0) {
            status = RequiredRoleRepairStatus.INVALID_RESPONSE;
        } else {
            status = RequiredRoleRepairStatus.NO_EVIDENCE;
        }
        return new RepairOutcome(
                merge.drafts(),
                new RequiredRoleRepairDiagnostics(
                        metadata.repairVersion(),
                        status,
                        1,
                        merge.acceptedPatches(),
                        merge.rejectedPatches(),
                        null,
                        merge.mentions()),
                usage);
    }

    private static RepairOutcome unchanged(
            List<EventMentionDraft> drafts,
            List<RequiredRoleRepairRequest> requests,
            EventExtractorMetadata metadata,
            RequiredRoleRepairStatus status,
            String error) {
        var mentions = requests.stream()
                .map(request -> RequiredRoleRepairMentionResult.unchanged(request, status, error))
                .toList();
        return new RepairOutcome(
                drafts,
                new RequiredRoleRepairDiagnostics(metadata.repairVersion(), status, 1, 0, 0, error, mentions),
                null);
    }

    private static String causeType(Throwable exception) {
        var cause = exception.getCause() == null ? exception : exception.getCause();
        return cause.getClass().getSimpleName();
    }

    /** {@code mentionIndexByDraft}: draft index to its position in {@code mentions}; rejected drafts are absent. */
    private record Conversion(
            List<EventMention> mentions,
            List<RejectedEventMention> rejected,
            Map<Integer, Integer> mentionIndexByDraft) {}

    private record RepairOutcome(
            List<EventMentionDraft> drafts, RequiredRoleRepairDiagnostics diagnostics, ModelTokenUsage usage) {}
}
