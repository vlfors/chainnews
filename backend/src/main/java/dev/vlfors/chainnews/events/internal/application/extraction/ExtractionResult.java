package dev.vlfors.chainnews.events.internal.application.extraction;

import dev.vlfors.chainnews.events.internal.application.port.ModelTokenUsage;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Validated result of one extraction run over one immutable article snapshot.
 */
public record ExtractionResult(
        UUID articleId,
        String contentHash,
        String segmenterVersion,
        String extractorVersion,
        String promptVersion,
        String schemaVersion,
        String model,
        List<ArticleSegment> segments,
        List<EventMention> mentions,
        RequiredRoleRepairDiagnostics requiredRoleRepair,
        List<RejectedEventMention> rejectedMentions,
        List<RelationClaim> relationClaims,
        List<RejectedRelationClaim> rejectedRelationClaims,
        ModelTokenUsage tokenUsage,
        int modelCalls,
        PropositionFunnel propositionFunnel,
        CoverageAudit coverageAudit) {

    /** Compatibility constructor for extraction adapters without a coverage ledger. */
    public ExtractionResult(
            UUID articleId,
            String contentHash,
            String segmenterVersion,
            String extractorVersion,
            String promptVersion,
            String schemaVersion,
            String model,
            List<ArticleSegment> segments,
            List<EventMention> mentions,
            RequiredRoleRepairDiagnostics requiredRoleRepair,
            List<RejectedEventMention> rejectedMentions,
            List<RelationClaim> relationClaims,
            List<RejectedRelationClaim> rejectedRelationClaims,
            ModelTokenUsage tokenUsage,
            int modelCalls,
            PropositionFunnel propositionFunnel) {
        this(
                articleId,
                contentHash,
                segmenterVersion,
                extractorVersion,
                promptVersion,
                schemaVersion,
                model,
                segments,
                mentions,
                requiredRoleRepair,
                rejectedMentions,
                relationClaims,
                rejectedRelationClaims,
                tokenUsage,
                modelCalls,
                propositionFunnel,
                CoverageAudit.notRun());
    }

    /** Result whose provider usage is unknown: one model call (REL-32 accounting starts with the extractor). */
    public ExtractionResult(
            UUID articleId,
            String contentHash,
            String segmenterVersion,
            String extractorVersion,
            String promptVersion,
            String schemaVersion,
            String model,
            List<ArticleSegment> segments,
            List<EventMention> mentions,
            RequiredRoleRepairDiagnostics requiredRoleRepair,
            List<RejectedEventMention> rejectedMentions,
            List<RelationClaim> relationClaims,
            List<RejectedRelationClaim> rejectedRelationClaims) {
        this(
                articleId,
                contentHash,
                segmenterVersion,
                extractorVersion,
                promptVersion,
                schemaVersion,
                model,
                segments,
                mentions,
                requiredRoleRepair,
                rejectedMentions,
                relationClaims,
                rejectedRelationClaims,
                null,
                1,
                null);
    }

    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    /** Result of an extractor contract without relation claims. */
    public ExtractionResult(
            UUID articleId,
            String contentHash,
            String segmenterVersion,
            String extractorVersion,
            String promptVersion,
            String schemaVersion,
            String model,
            List<ArticleSegment> segments,
            List<EventMention> mentions,
            RequiredRoleRepairDiagnostics requiredRoleRepair,
            List<RejectedEventMention> rejectedMentions) {
        this(
                articleId,
                contentHash,
                segmenterVersion,
                extractorVersion,
                promptVersion,
                schemaVersion,
                model,
                segments,
                mentions,
                requiredRoleRepair,
                rejectedMentions,
                List.of(),
                List.of());
    }

    /** Result in which every extractor draft passed the trust boundary. */
    public ExtractionResult(
            UUID articleId,
            String contentHash,
            String segmenterVersion,
            String extractorVersion,
            String promptVersion,
            String schemaVersion,
            String model,
            List<ArticleSegment> segments,
            List<EventMention> mentions,
            RequiredRoleRepairDiagnostics requiredRoleRepair) {
        this(
                articleId,
                contentHash,
                segmenterVersion,
                extractorVersion,
                promptVersion,
                schemaVersion,
                model,
                segments,
                mentions,
                requiredRoleRepair,
                List.of());
    }

    public ExtractionResult {
        Objects.requireNonNull(articleId, "articleId must not be null");
        if (propositionFunnel == null) {
            propositionFunnel = new PropositionFunnel(
                    0,
                    relationClaims == null ? 0 : relationClaims.size(),
                    relationClaims == null ? 0 : relationClaims.size(),
                    relationClaims == null ? 0 : relationClaims.size(),
                    rejectedRelationClaims == null ? 0 : rejectedRelationClaims.size(),
                    Map.of());
        }
        if (coverageAudit == null) coverageAudit = CoverageAudit.notRun();
        contentHash = requireText(contentHash, "contentHash");
        if (!SHA_256.matcher(contentHash).matches()) {
            throw new IllegalArgumentException("contentHash must be a lowercase SHA-256 value");
        }
        segmenterVersion = requireText(segmenterVersion, "segmenterVersion");
        extractorVersion = requireText(extractorVersion, "extractorVersion");
        promptVersion = requireText(promptVersion, "promptVersion");
        schemaVersion = requireText(schemaVersion, "schemaVersion");
        model = requireText(model, "model");
        segments = List.copyOf(Objects.requireNonNull(segments, "segments must not be null"));
        mentions = List.copyOf(Objects.requireNonNull(mentions, "mentions must not be null"));
        Objects.requireNonNull(requiredRoleRepair, "requiredRoleRepair must not be null");
        rejectedMentions = List.copyOf(Objects.requireNonNull(rejectedMentions, "rejectedMentions must not be null"));
        for (var mention : mentions) {
            Objects.requireNonNull(mention, "mention must not be null");
            if (!articleId.equals(mention.articleId()) || !contentHash.equals(mention.contentHash())) {
                throw new IllegalArgumentException("mention must reference the result article snapshot");
            }
        }
        relationClaims = List.copyOf(Objects.requireNonNull(relationClaims, "relationClaims must not be null"));
        rejectedRelationClaims =
                List.copyOf(Objects.requireNonNull(rejectedRelationClaims, "rejectedRelationClaims must not be null"));
        if (modelCalls < 1) {
            throw new IllegalArgumentException("modelCalls must be positive");
        }
        for (var claim : relationClaims) {
            if (claim.causeMentionIndex() >= mentions.size() || claim.effectMentionIndex() >= mentions.size()) {
                throw new IllegalArgumentException("relation claim must reference mentions of this result");
            }
        }
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        var normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return normalized;
    }
}
