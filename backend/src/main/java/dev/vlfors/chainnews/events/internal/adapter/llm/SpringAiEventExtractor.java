package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.BenchmarkDispatchFence;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegment;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractedArticleDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRolePatchDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairRequest;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaimDraft;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractionCallException;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractorMetadata;
import dev.vlfors.chainnews.events.internal.application.port.ModelTokenUsage;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallOutcomeUnknownException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/**
 * Provider-neutral Spring AI implementation of the event extraction port.
 *
 * <p>Provider selection and model defaults belong to the injected
 * {@link ChatModel}. This adapter owns only prompt mapping and strict response
 * decoding. The required-role repair uses the same configured model and
 * therefore the same bounded provider retry.</p>
 *
 * <p>The reported prompt and schema versions combine the extraction and repair
 * versions, so changing either produces a new reproducible extraction run.</p>
 */
public final class SpringAiEventExtractor implements EventExtractor {

    private static final Logger log = LoggerFactory.getLogger(SpringAiEventExtractor.class);

    public static final String VERSION = "spring-ai-event-extractor-v9";
    /** REL-119 open event-only response with per-element validation. */
    public static final String SCHEMA_VERSION = "event-extraction-response-v8-open-mentions-v1";
    /** @deprecated Replay label for the old combined extraction/proposition response. */
    @Deprecated
    public static final String PROPOSITION_SCHEMA_VERSION = "event-extraction-response-v7-grounded-types-v1";

    public static final String REPAIR_SCHEMA_VERSION = "required-role-repair-response-v1";
    public static final String REPAIR_VERSION =
            RequiredRoleRepairPromptFactory.PROMPT_VERSION + "+" + REPAIR_SCHEMA_VERSION;

    private final ChatModel chatModel;
    private final EventExtractionPromptFactory promptFactory;
    private final EventExtractionResponseDecoder responseDecoder;
    private final RequiredRoleRepairPromptFactory repairPromptFactory;
    private final RequiredRoleRepairResponseDecoder repairResponseDecoder;
    private final EventExtractorMetadata metadata;
    private final PaidCallGate paidCalls;

    public SpringAiEventExtractor(
            ChatModel chatModel,
            EventExtractionPromptFactory promptFactory,
            EventExtractionResponseDecoder responseDecoder,
            RequiredRoleRepairPromptFactory repairPromptFactory,
            RequiredRoleRepairResponseDecoder repairResponseDecoder,
            String model) {
        this(
                chatModel,
                promptFactory,
                responseDecoder,
                repairPromptFactory,
                repairResponseDecoder,
                model,
                PaidCallGate.disabled());
    }

    public SpringAiEventExtractor(
            ChatModel chatModel,
            EventExtractionPromptFactory promptFactory,
            EventExtractionResponseDecoder responseDecoder,
            RequiredRoleRepairPromptFactory repairPromptFactory,
            RequiredRoleRepairResponseDecoder repairResponseDecoder,
            String model,
            PaidCallGate paidCalls) {
        this.chatModel = Objects.requireNonNull(chatModel, "chatModel must not be null");
        this.promptFactory = Objects.requireNonNull(promptFactory, "promptFactory must not be null");
        this.responseDecoder = Objects.requireNonNull(responseDecoder, "responseDecoder must not be null");
        this.repairPromptFactory = Objects.requireNonNull(repairPromptFactory, "repairPromptFactory must not be null");
        this.repairResponseDecoder =
                Objects.requireNonNull(repairResponseDecoder, "repairResponseDecoder must not be null");
        this.paidCalls = Objects.requireNonNull(paidCalls, "paidCalls must not be null");
        var configuredModel = requireText(model, "model");
        var propositions = promptFactory.propositionPassConfigured();
        this.metadata = new EventExtractorMetadata(
                VERSION,
                promptFactory.promptVersion()
                        + (propositions ? "+" + EventExtractionPromptFactory.PROPOSITION_PASS_VERSION : "")
                        + (propositions
                                ? "+" + EventExtractionPromptFactory.PROPOSITION_COMPLETENESS_REPAIR_VERSION
                                : "")
                        + "+" + EventExtractionPromptFactory.MENTION_COVERAGE_PASS_VERSION
                        + (propositions ? "+" + EventExtractionPromptFactory.CAUSAL_ENDPOINT_RECOVERY_VERSION : "")
                        + "+" + RequiredRoleRepairPromptFactory.PROMPT_VERSION,
                SCHEMA_VERSION + "+" + REPAIR_SCHEMA_VERSION,
                configuredModel,
                REPAIR_VERSION);
    }

    @Override
    public EventExtractorMetadata metadata() {
        return metadata;
    }

    @Override
    public ExtractedArticleDraft extract(ArticleForExtraction article, List<ArticleSegment> segments) {
        var response = callModel(article, "PRIMARY", promptFactory.create(article, segments));
        ExtractedArticleDraft decoded;
        try {
            decoded = responseDecoder.decode(response.getResult().getOutput().getText());
        } catch (InvalidEventExtractionResponseException exception) {
            log.warn(
                    "Event extraction response rejected articleId={} promptVersion={} schemaVersion={} violations={}",
                    article.articleId(),
                    promptFactory.promptVersion(),
                    metadata.schemaVersion(),
                    exception.violations());
            throw exception;
        }
        // REL-119: the initial pass is mention-only even when a legacy-compatible
        // envelope contains relationClaims. Propositions have their own pass.
        return decoded.withoutRelationClaims().withUsage(usage(response));
    }

    @Override
    public ExtractedArticleDraft extractStructuralRepair(ArticleForExtraction article, List<ArticleSegment> segments) {
        var response = callModel(article, "STRUCTURAL_REPAIR", promptFactory.create(article, segments));
        var decoded = responseDecoder.decode(response.getResult().getOutput().getText());
        return decoded.withoutRelationClaims().withUsage(usage(response));
    }

    @Override
    public boolean emptyResultRecoveryEnabled() {
        return false;
    }

    @Override
    public boolean mentionCoveragePassEnabled() {
        return true;
    }

    @Override
    public ExtractedArticleDraft extractMissingMentions(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> extracted) {
        var response = callModel(
                article, "MENTION_COVERAGE", promptFactory.createMentionCoveragePass(article, segments, extracted));
        var decoded = responseDecoder.decode(response.getResult().getOutput().getText());
        return decoded.withoutRelationClaims().withUsage(usage(response));
    }

    @Override
    public boolean causalEndpointRecoveryEnabled() {
        return promptFactory.propositionPassConfigured();
    }

    @Override
    public ExtractedArticleDraft recoverCausalEndpoints(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> extracted) {
        var response = callModel(
                article,
                "CAUSAL_ENDPOINT_RECOVERY",
                promptFactory.createCausalEndpointRecoveryPass(article, segments, extracted));
        var decoded = responseDecoder.decode(response.getResult().getOutput().getText());
        return decoded.withoutRelationClaims().withUsage(usage(response));
    }

    @Override
    public boolean propositionPassEnabled() {
        return promptFactory.propositionPassConfigured();
    }

    @Override
    public ExtractedArticleDraft extractPropositions(
            ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> mentions) {
        var response =
                callModel(article, "PROPOSITION", promptFactory.createPropositionPass(article, segments, mentions));
        var keys = new LinkedHashMap<String, Integer>();
        for (var index = 0; index < mentions.size(); index++) keys.put("M" + (index + 1), index);
        var claims =
                responseDecoder.decodeClaims(response.getResult().getOutput().getText(), keys);
        return new ExtractedArticleDraft(List.of(), claims, usage(response));
    }

    @Override
    public boolean propositionCompletenessRepairEnabled() {
        return promptFactory.propositionPassConfigured();
    }

    @Override
    public ExtractedArticleDraft repairPropositionCompleteness(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> mentions,
            List<RelationClaimDraft> alreadyExtracted) {
        var response = callModel(
                article,
                "PROPOSITION_COMPLETENESS_REPAIR",
                promptFactory.createPropositionCompletenessRepairPass(article, segments, mentions, alreadyExtracted));
        var keys = new LinkedHashMap<String, Integer>();
        for (var index = 0; index < mentions.size(); index++) keys.put("M" + (index + 1), index);
        var claims =
                responseDecoder.decodeClaims(response.getResult().getOutput().getText(), keys);
        return new ExtractedArticleDraft(List.of(), claims, usage(response));
    }

    @Override
    public List<RequiredRolePatchDraft> repairRequiredRoles(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> extracted,
            List<RequiredRoleRepairRequest> requests) {
        return repairRequiredRolesWithUsage(article, segments, extracted, requests)
                .patches();
    }

    @Override
    public RepairResponse repairRequiredRolesWithUsage(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> extracted,
            List<RequiredRoleRepairRequest> requests) {
        var response = callModel(
                article, "REQUIRED_ROLE_REPAIR", repairPromptFactory.create(article, segments, extracted, requests));
        return new RepairResponse(
                repairResponseDecoder.decode(response.getResult().getOutput().getText()), usage(response));
    }

    /** Provider-reported usage (REL-32); null parts when the provider reports none. */
    static ModelTokenUsage usage(ChatResponse response) {
        var metadata = response.getMetadata();
        var usage = metadata == null ? null : metadata.getUsage();
        // Spring AI reports a missing provider usage as EmptyUsage (all zero): that is unknown, not zero.
        if (usage == null || usage instanceof EmptyUsage) return null;
        var cached = usage.getCacheReadInputTokens();
        return new ModelTokenUsage(
                usage.getPromptTokens(), usage.getCompletionTokens(), cached == null ? null : Math.toIntExact(cached));
    }

    private ChatResponse callModel(ArticleForExtraction article, String kind, EventExtractionPrompt extractionPrompt) {
        return callModel(
                article,
                kind,
                new Prompt(List.of(
                        new SystemMessage(extractionPrompt.systemInstruction()),
                        new UserMessage(extractionPrompt.userMessage()))));
    }

    private ChatResponse callModel(ArticleForExtraction article, String kind, Prompt originalPrompt) {
        ChatResponse response;
        try {
            paidCalls.registerArticle(article.articleId().toString());
            var request = new PaidCallRequest(
                    PaidCallStage.EXTRACTION,
                    article.paidWorkId() + ":" + kind,
                    1,
                    1,
                    kind,
                    "openrouter",
                    metadata.model(),
                    PaidCallRequest.inputUpperBound(originalPrompt.getInstructions().stream()
                            .map(message -> message.getText())
                            .toArray(String[]::new)));
            response = paidCalls.callWithOutputLimit(
                    request,
                    maximum -> {
                        var prompt = withPaidOutputLimit(originalPrompt, maximum);
                        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.EXTRACTION, 0);
                        return chatModel.call(prompt);
                    },
                    SpringAiEventExtractor::paidUsage);
        } catch (BenchmarkDispatchFence.BenchmarkDispatchClosedException closed) {
            throw closed;
        } catch (PaidBudgetBlockedException blocked) {
            throw blocked;
        } catch (PaidCallOutcomeUnknownException unknown) {
            if (unknown.getCause() instanceof BenchmarkDispatchFence.BenchmarkDispatchClosedException closed) {
                throw closed;
            }
            throw unknown;
        } catch (RuntimeException exception) {
            throw new EventExtractionCallException(exception);
        }
        response = requireResponse(response);
        var usage =
                response.getMetadata() == null ? null : response.getMetadata().getUsage();
        if (usage != null && !(usage instanceof EmptyUsage)) {
            BenchmarkDispatchFence.recordUsage(
                    Math.max(0, usage.getPromptTokens()), Math.max(0, usage.getCompletionTokens()));
        } else {
            BenchmarkDispatchFence.recordUnknownUsage();
        }
        return response;
    }

    private Prompt withPaidOutputLimit(Prompt prompt, Integer maximum) {
        if (maximum == null) return prompt;
        var options = chatModel.getOptions().mutate().maxTokens(maximum).build();
        return new Prompt(prompt.getInstructions(), options);
    }

    private static PaidCallUsage paidUsage(ChatResponse response) {
        var usage = response == null || response.getMetadata() == null
                ? null
                : response.getMetadata().getUsage();
        if (usage == null || usage instanceof EmptyUsage) {
            return new PaidCallUsage(null, null, null);
        }
        return new PaidCallUsage(
                asLong(usage.getPromptTokens()),
                asLong(usage.getCompletionTokens()),
                usage.getCacheReadInputTokens(),
                response.getMetadata().getId());
    }

    private static Long asLong(Number value) {
        return value == null ? null : value.longValue();
    }

    private static ChatResponse requireResponse(ChatResponse response) {
        if (response == null || response.getResult() == null) {
            throw new InvalidEventExtractionResponseException(List.of("$ [model]: response contains no generation"));
        }
        return response;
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
