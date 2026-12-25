package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegment;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaimDraft;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Builds versioned, provider-neutral messages for event extraction.
 *
 * <p>The system instruction is loaded from an immutable classpath resource.
 * Article data is serialized as JSON in a separate user message so untrusted
 * source text cannot alter the message structure.</p>
 */
@Component
public final class EventExtractionPromptFactory {

    /** REL-119: open event-only extraction; classification and propositions are separate stages. */
    public static final String PROMPT_VERSION = "event-extraction-prompt-v13-episode-reference";
    /** @deprecated Kept as a replay label for extraction runs created by the old combined prompt. */
    @Deprecated
    public static final String PROPOSITION_PROMPT_VERSION = "event-extraction-prompt-v9";
    /** REL-77: separate pass over mentions the first response already extracted. */
    public static final String PROPOSITION_PASS_VERSION = "semantic-proposition-pass-v5-market-binding";

    public static final String PROPOSITION_COMPLETENESS_REPAIR_VERSION =
            "proposition-completeness-repair-v2-market-binding";
    /** @deprecated Empty and non-empty recovery are unified by {@link #MENTION_COVERAGE_PASS_VERSION}. */
    @Deprecated
    public static final String EMPTY_RESULT_RECOVERY_VERSION = "empty-extraction-recovery-v1";

    public static final String MENTION_COVERAGE_PASS_VERSION = "event-coverage-audit-v1";
    /** REL-128: bounded recovery of explicit events missing from a causal proposition endpoint. */
    public static final String CAUSAL_ENDPOINT_RECOVERY_VERSION = "causal-endpoint-recovery-v2-reference-binding";

    private static final String SYSTEM_INSTRUCTION_RESOURCE = "prompts/event-extraction/v11/system.md";
    private static final String PROPOSITION_PASS_RESOURCE = "prompts/event-extraction/v10/semantic-proposition-pass.md";
    private static final String MENTION_COVERAGE_PASS_RESOURCE = "prompts/event-extraction/v11/coverage-audit.md";
    private static final String CAUSAL_ENDPOINT_RECOVERY_RESOURCE =
            "prompts/event-extraction/v11/causal-endpoint-recovery.md";
    private static final String PROPOSITION_COMPLETENESS_REPAIR_RESOURCE =
            "prompts/event-extraction/v11/proposition-completeness-repair.md";

    private final ObjectMapper objectMapper;
    private final String systemInstruction;
    private final String propositionPassInstruction;
    private final String mentionCoveragePassInstruction;
    private final String causalEndpointRecoveryInstruction;
    private final String propositionCompletenessRepairInstruction;
    private final boolean propositionsV2;

    /** @deprecated Prefer configuration injection; this keeps the separate proposition pass disabled. */
    @Deprecated
    public EventExtractionPromptFactory(ObjectMapper objectMapper) {
        this(objectMapper, false);
    }

    @Autowired
    public EventExtractionPromptFactory(
            ObjectMapper objectMapper,
            @Value("${chainnews.events.extraction.propositions-v2-enabled:false}") boolean propositionsV2) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.propositionsV2 = propositionsV2;
        this.propositionPassInstruction = propositionsV2 ? loadResource(PROPOSITION_PASS_RESOURCE) : "";
        this.mentionCoveragePassInstruction = loadResource(MENTION_COVERAGE_PASS_RESOURCE);
        this.causalEndpointRecoveryInstruction = propositionsV2 ? loadResource(CAUSAL_ENDPOINT_RECOVERY_RESOURCE) : "";
        this.propositionCompletenessRepairInstruction =
                propositionsV2 ? loadResource(PROPOSITION_COMPLETENESS_REPAIR_RESOURCE) : "";
        this.systemInstruction = classificationContract(loadResource(SYSTEM_INSTRUCTION_RESOURCE));
    }

    public String promptVersion() {
        return PROMPT_VERSION;
    }

    public boolean propositionPassConfigured() {
        return propositionsV2;
    }

    public EventExtractionPrompt create(ArticleForExtraction article, List<ArticleSegment> segments) {
        Objects.requireNonNull(article, "article must not be null");
        var validatedSegments = validateSegments(article, segments);

        var input = objectMapper.createObjectNode();
        var untrustedArticle = input.putObject("untrustedArticle");
        untrustedArticle.put("title", article.title());
        untrustedArticle.put("publishedAt", article.publishedAt().toString());
        untrustedArticle.put("language", article.language());

        var segmentNodes = untrustedArticle.putArray("segments");
        for (var segment : validatedSegments) {
            var segmentNode = segmentNodes.addObject();
            segmentNode.put("id", segment.id());
            segmentNode.put("text", segment.text());
        }

        return new EventExtractionPrompt(promptVersion(), systemInstruction, objectMapper.writeValueAsString(input));
    }

    /** @deprecated Empty and non-empty first results use the same coverage audit. */
    @Deprecated
    public EventExtractionPrompt createAfterEmptyResult(ArticleForExtraction article, List<ArticleSegment> segments) {
        return createMentionCoveragePass(article, segments, List.of());
    }

    /** A bounded completeness check for a non-empty first response. It may return only omitted mentions. */
    public EventExtractionPrompt createMentionCoveragePass(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> mentions) {
        Objects.requireNonNull(mentions, "mentions must not be null");
        var initial = create(article, segments);
        var input = (ObjectNode) objectMapper.readTree(initial.userMessage());
        appendMentionSummaries(input, "alreadyExtractedMentions", mentions);
        return new EventExtractionPrompt(
                MENTION_COVERAGE_PASS_VERSION,
                initial.systemInstruction() + "\n\n" + mentionCoveragePassInstruction,
                objectMapper.writeValueAsString(input));
    }

    /**
     * One causal-aware completeness pass. It may add only explicit missing endpoint events and may not
     * emit a proposition; the following proposition pass remains the only relation extractor.
     */
    public EventExtractionPrompt createCausalEndpointRecoveryPass(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> mentions) {
        if (!propositionsV2) throw new IllegalStateException("causal endpoint recovery is disabled");
        Objects.requireNonNull(mentions, "mentions must not be null");
        var initial = create(article, segments);
        var input = (ObjectNode) objectMapper.readTree(initial.userMessage());
        appendMentionSummaries(input, "alreadyExtractedMentions", mentions);
        return new EventExtractionPrompt(
                CAUSAL_ENDPOINT_RECOVERY_VERSION,
                initial.systemInstruction() + "\n\n" + causalEndpointRecoveryInstruction,
                objectMapper.writeValueAsString(input));
    }

    /** Mentions keep the draft order keys {@code M1}, {@code M2}, … The pass must not invent events. */
    public EventExtractionPrompt createPropositionPass(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> mentions) {
        if (!propositionsV2) throw new IllegalStateException("proposition pass is disabled");
        Objects.requireNonNull(article, "article must not be null");
        Objects.requireNonNull(mentions, "mentions must not be null");
        var validatedSegments = validateSegments(article, segments);
        var input = objectMapper.createObjectNode();
        var untrustedArticle = input.putObject("untrustedArticle");
        untrustedArticle.put("title", article.title());
        untrustedArticle.put("publishedAt", article.publishedAt().toString());
        untrustedArticle.put("language", article.language());
        var segmentNodes = untrustedArticle.putArray("segments");
        for (var segment : validatedSegments) {
            var segmentNode = segmentNodes.addObject();
            segmentNode.put("id", segment.id());
            segmentNode.put("text", segment.text());
        }
        var mentionNodes = input.putArray("extractedMentions");
        for (var index = 0; index < mentions.size(); index++) {
            var mention = mentions.get(index);
            var node = mentionNodes.addObject();
            node.put("key", "M" + (index + 1));
            node.put("rawTypeLabel", mention.rawTypeLabel());
            if (mention.type() != null) node.put("canonicalType", mention.type().name());
            node.put("statement", mention.statement());
        }
        return new EventExtractionPrompt(
                PROPOSITION_PASS_VERSION, propositionPassInstruction, objectMapper.writeValueAsString(input));
    }

    public EventExtractionPrompt createPropositionCompletenessRepairPass(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> mentions,
            List<RelationClaimDraft> alreadyExtracted) {
        var initial = createPropositionPass(article, segments, mentions);
        var input = (ObjectNode) objectMapper.readTree(initial.userMessage());
        var claims = input.putArray("alreadyExtractedPropositions");
        for (var claim : alreadyExtracted) {
            if (!Boolean.TRUE.equals(claim.authorPresentsAsExplanation())
                    || claim.causeDraftIndex() == null
                    || claim.effectDraftIndex() == null) continue;
            var node = claims.addObject();
            node.put("causeKey", "M" + (claim.causeDraftIndex() + 1));
            node.put("effectKey", "M" + (claim.effectDraftIndex() + 1));
            node.put("polarity", claim.polarity());
            node.put("negated", Boolean.TRUE.equals(claim.negated()));
        }
        return new EventExtractionPrompt(
                PROPOSITION_COMPLETENESS_REPAIR_VERSION,
                initial.systemInstruction() + "\n\n" + propositionCompletenessRepairInstruction,
                objectMapper.writeValueAsString(input));
    }

    private void appendMentionSummaries(ObjectNode input, String field, List<EventMentionDraft> mentions) {
        var mentionNodes = input.putArray(field);
        for (var index = 0; index < mentions.size(); index++) {
            var mention = mentions.get(index);
            var node = mentionNodes.addObject();
            node.put("key", "M" + (index + 1));
            node.put("rawTypeLabel", mention.rawTypeLabel());
            if (mention.type() != null) node.put("canonicalType", mention.type().name());
            node.put("statement", mention.statement());
            var evidence = node.putArray("evidenceSegmentIds");
            if (mention.evidence() != null) {
                mention.evidence().stream()
                        .map(item -> item.segmentId())
                        .filter(Objects::nonNull)
                        .distinct()
                        .forEach(evidence::add);
            }
        }
    }

    private static List<ArticleSegment> validateSegments(ArticleForExtraction article, List<ArticleSegment> segments) {
        Objects.requireNonNull(segments, "segments must not be null");
        var copy = List.copyOf(segments);
        if (copy.isEmpty()) {
            throw new IllegalArgumentException("segments must not be empty");
        }

        var content = article.content();
        var ids = new HashSet<String>();
        var previousEnd = -1;
        for (var index = 0; index < copy.size(); index++) {
            var segment = copy.get(index);
            if (!ids.add(segment.id())) {
                throw new IllegalArgumentException("segments contain duplicate id: " + segment.id());
            }
            var expectedId = "P%03d".formatted(index + 1);
            if (!segment.id().equals(expectedId)) {
                throw new IllegalArgumentException("segment id must be " + expectedId + " at index " + index);
            }
            if (segment.startOffset() < previousEnd) {
                throw new IllegalArgumentException("segments must be ordered and non-overlapping");
            }
            if (segment.endOffset() > content.length()
                    || !content.regionMatches(
                            segment.startOffset(),
                            segment.text(),
                            0,
                            segment.text().length())) {
                throw new IllegalArgumentException("segment " + segment.id() + " does not match article content");
            }
            previousEnd = segment.endOffset();
        }
        return copy;
    }

    private static String loadResource(String resource) {
        var classLoader = EventExtractionPromptFactory.class.getClassLoader();
        try (var input = classLoader.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IllegalStateException("Missing system instruction resource: " + resource);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read system instruction resource: " + resource, exception);
        }
    }

    private static String classificationContract(String instruction) {
        return instruction
                .replace("{{CANONICAL_EVENT_TYPES}}", enumNames(EventType.values()))
                .replace("{{CANONICAL_ARGUMENT_ROLES}}", enumNames(EventArgumentRole.values()));
    }

    private static String enumNames(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).collect(Collectors.joining(", "));
    }
}
