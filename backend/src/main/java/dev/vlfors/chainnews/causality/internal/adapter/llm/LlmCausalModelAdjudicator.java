package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.BenchmarkDispatchFence;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.internal.application.analysis.CausalModelEscalationPolicy;
import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewVerdict;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.analysis.PendingModelReview;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderFailureCode;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderOutcomeUnknownException;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelAdjudicator;
import dev.vlfors.chainnews.causality.internal.application.port.OpenModelAdjudicator;
import dev.vlfors.chainnews.causality.internal.application.analysis.OpenPendingModelReview;
import dev.vlfors.chainnews.causality.internal.application.analysis.OpenModelAdjudication;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.analysis.FinalAdjudicationContract;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCallException;
import dev.vlfors.chainnews.causality.internal.application.analysis.ReviewSchemaException;
import dev.vlfors.chainnews.causality.internal.application.analysis.SemanticContractException;
import dev.vlfors.chainnews.causality.internal.application.analysis.SemanticRepairAudit;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/** Calls Terra/Sol with the exact immutable facts; Sol additionally receives prior review results. */
public final class LlmCausalModelAdjudicator implements CausalModelAdjudicator, OpenModelAdjudicator {
    private final Supplier<ChatModel> chatModel;
    private final Supplier<ChatModel> terraChatModel;
    private final CausalModelReviewResources resources;
    private final Function<String, ModelReviewVerdict> decoder;
    private final ObjectMapper objectMapper;
    private final String terraModel;
    private final String solModel;
    private final CausalityTelemetry telemetry;
    private final double terraInputCost;
    private final double terraOutputCost;
    private final double solInputCost;
    private final double solOutputCost;
    private final CausalModelReviewCallStore calls;
    private final CausalityClock clock;
    private final BoundedProviderCall providerCalls;
    private final PaidCallGate paidCalls;

    public LlmCausalModelAdjudicator(
            Supplier<ChatModel> chatModel,
            CausalModelReviewResources resources,
            ObjectMapper objectMapper,
            String terraModel,
            String solModel,
            CausalityTelemetry telemetry,
            double terraInputCost,
            double terraOutputCost,
            double solInputCost,
            double solOutputCost,
            CausalModelReviewCallStore calls,
            CausalityClock clock) {
        this(
                chatModel,
                chatModel,
                resources,
                objectMapper,
                terraModel,
                solModel,
                telemetry,
                terraInputCost,
                terraOutputCost,
                solInputCost,
                solOutputCost,
                calls,
                clock,
                Duration.ofMinutes(4),
                PaidCallGate.disabled());
    }

    LlmCausalModelAdjudicator(
            Supplier<ChatModel> chatModel,
            Supplier<ChatModel> terraChatModel,
            CausalModelReviewResources resources,
            ObjectMapper objectMapper,
            String terraModel,
            String solModel,
            CausalityTelemetry telemetry,
            double terraInputCost,
            double terraOutputCost,
            double solInputCost,
            double solOutputCost,
            CausalModelReviewCallStore calls,
            CausalityClock clock) {
        this(
                chatModel,
                terraChatModel,
                resources,
                objectMapper,
                terraModel,
                solModel,
                telemetry,
                terraInputCost,
                terraOutputCost,
                solInputCost,
                solOutputCost,
                calls,
                clock,
                Duration.ofMinutes(4),
                PaidCallGate.disabled());
    }

    LlmCausalModelAdjudicator(
            Supplier<ChatModel> chatModel,
            Supplier<ChatModel> terraChatModel,
            CausalModelReviewResources resources,
            ObjectMapper objectMapper,
            String terraModel,
            String solModel,
            CausalityTelemetry telemetry,
            double terraInputCost,
            double terraOutputCost,
            double solInputCost,
            double solOutputCost,
            CausalModelReviewCallStore calls,
            CausalityClock clock,
            Duration providerCallTimeout) {
        this(
                chatModel,
                terraChatModel,
                resources,
                objectMapper,
                terraModel,
                solModel,
                telemetry,
                terraInputCost,
                terraOutputCost,
                solInputCost,
                solOutputCost,
                calls,
                clock,
                providerCallTimeout,
                PaidCallGate.disabled());
    }

    LlmCausalModelAdjudicator(
            Supplier<ChatModel> chatModel,
            Supplier<ChatModel> terraChatModel,
            CausalModelReviewResources resources,
            ObjectMapper objectMapper,
            String terraModel,
            String solModel,
            CausalityTelemetry telemetry,
            double terraInputCost,
            double terraOutputCost,
            double solInputCost,
            double solOutputCost,
            CausalModelReviewCallStore calls,
            CausalityClock clock,
            Duration providerCallTimeout,
            PaidCallGate paidCalls) {
        this.chatModel = Objects.requireNonNull(chatModel);
        this.terraChatModel = Objects.requireNonNull(terraChatModel);
        this.resources = Objects.requireNonNull(resources);
        this.decoder = resources.schemaVersion().equals(CausalModelReviewResources.FINAL_SCHEMA_VERSION)
                ? new FinalAdjudicationDecoder(objectMapper)::decode
                : new CausalModelReviewDecoder(objectMapper)::decode;
        this.objectMapper = objectMapper;
        this.terraModel = terraModel;
        this.solModel = solModel;
        this.telemetry = Objects.requireNonNull(telemetry);
        this.terraInputCost = terraInputCost;
        this.terraOutputCost = terraOutputCost;
        this.solInputCost = solInputCost;
        this.solOutputCost = solOutputCost;
        this.calls = Objects.requireNonNull(calls);
        this.clock = Objects.requireNonNull(clock);
        this.providerCalls = new BoundedProviderCall(providerCallTimeout);
        this.paidCalls = Objects.requireNonNull(paidCalls);
    }

    @Override
    public ModelReviewVerdict adjudicate(PendingModelReview request, CausalAnalysisDetail analysis) {
        var model = model(request.request().nextTier());
        var tier = request.request().nextTier();
        var durable = calls.begin(request.request(), promptVersion(), model, clock.now());
        if (durable.state() == CausalModelReviewCallStore.State.COMPLETED) {
            return decodeOrRepair(request, analysis, durable.response(), tier, model);
        }
        if (durable.state() == CausalModelReviewCallStore.State.OUTCOME_UNKNOWN) {
            throw new ProviderOutcomeUnknownException(
                    "previous provider call outcome is unknown; explicit redrive is required");
        }
        var started = System.nanoTime();
        try {
            var provider = provider(tier);
            var options = provider.getOptions().mutate().temperature(0.0);
            if (!model.isBlank()) options.model(model);
            BenchmarkDispatchFence.admitReview("candidate:" + request.request().candidateId(), tier.name());
            var response = callProvider(
                    request,
                    promptVersion(),
                    tier,
                    provider,
                    new Prompt(
                            List.of(
                                    new SystemMessage(resources.system() + "\n\n" + resources.schema()),
                                    new UserMessage(user(request, analysis))),
                            options.build()));
            if (response == null
                    || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                throw new ProviderCallException("provider returned no adjudication", null);
            }
            var usage = response.getMetadata() == null
                    ? null
                    : response.getMetadata().getUsage();
            var input = usage == null ? null : usage.getPromptTokens();
            var output = usage == null ? null : usage.getCompletionTokens();
            var cached = usage == null ? null : usage.getCacheReadInputTokens();
            var responseText = response.getResult().getOutput().getText();
            recordUsage(input, output);
            var latency = elapsed(started);
            calls.complete(
                    request.request(), promptVersion(), responseText, input, output, cached, latency, clock.now());
            try {
                var verdict = decoder.apply(responseText);
                telemetry.modelReviewProviderCall(
                        tier.name(), "success", latency, input, output, cached, estimatedCost(tier, input, output));
                return acceptDecoded(request, analysis, responseText, verdict, tier, model);
            } catch (ReviewSchemaException schema) {
                return repair(request, analysis, responseText, schema, tier, model);
            }
        } catch (SemanticContractException semantic) {
            throw semantic;
        } catch (BenchmarkDispatchFence.BenchmarkDispatchClosedException closed) {
            throw closed;
        } catch (PaidBudgetBlockedException blocked) {
            throw blocked;
        } catch (ProviderCallException failure) {
            calls.failed(request.request(), promptVersion(), ProviderFailureCode.classify(failure), clock.now());
            telemetry.modelReviewProviderCall(tier.name(), "provider_error", elapsed(started), null, null, null, null);
            throw failure;
        } catch (CausalityContractException failure) {
            telemetry.modelReviewProviderCall(tier.name(), "contract_error", elapsed(started), null, null, null, null);
            throw failure;
        } catch (RuntimeException failure) {
            calls.failed(request.request(), promptVersion(), ProviderFailureCode.classify(failure), clock.now());
            telemetry.modelReviewProviderCall(tier.name(), "provider_error", elapsed(started), null, null, null, null);
            throw new ProviderCallException(
                    "model review call failed: " + failure.getClass().getSimpleName(), failure);
        }
    }

    /** Open-endpoint review over the same immutable dossier used by Luna. Terra remains blind to Luna's verdict. */
    @Override
    public OpenModelAdjudication adjudicate(OpenPendingModelReview request) {
        var tier = request.tier();
        var model = model(tier);
        var provider = provider(tier);
        var options = provider.getOptions().mutate().temperature(0.0);
        if (!model.isBlank()) options.model(model);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("tier", tier.name());
        payload.put("dossier", request.dossier());
        if (tier == CausalModelTier.SOL) {
            payload.put("deterministicVerification", request.verification());
            payload.put("lunaAssessment", request.lunaAssessment());
            payload.put("terraReview", request.previousReview());
        }
        var started = System.nanoTime();
        try {
            BenchmarkDispatchFence.admitReview(
                    "open:" + request.dossier().hypothesis().paidWorkKey(), tier.name());
            var prompt = new Prompt(
                    List.of(
                            new SystemMessage(resources.system() + "\n\n" + resources.schema()),
                            new UserMessage(objectMapper.writeValueAsString(payload))),
                    options.build());
            var response = callOpenProvider(request, promptVersion(), tier, provider, prompt);
            if (response == null
                    || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                throw new ProviderCallException("provider returned no open adjudication", null);
            }
            var usage = response.getMetadata() == null
                    ? null
                    : response.getMetadata().getUsage();
            var input = usage == null ? null : usage.getPromptTokens();
            var output = usage == null ? null : usage.getCompletionTokens();
            var cached = usage == null ? null : usage.getCacheReadInputTokens();
            recordUsage(input, output);
            var verdict = decoder.apply(response.getResult().getOutput().getText());
            if (verdict.finalAdjudication() == null) {
                throw new CausalityContractException("open review requires final adjudication contract");
            }
            FinalAdjudicationContract.check(
                    verdict.finalAdjudication(),
                    request.dossier().hypothesis().source().endpointId(),
                    request.dossier().hypothesis().target().endpointId(),
                    request.dossier().evidenceCatalog().stream()
                            .map(item -> new FinalAdjudicationContract.CitedEvidence(
                                    item.evidenceId(), item.causeEndpointId(), item.effectEndpointId()))
                            .toList());
            var latency = elapsed(started);
            telemetry.modelReviewProviderCall(
                    tier.name(), "success", latency, input, output, cached, estimatedCost(tier, input, output));
            return new OpenModelAdjudication(verdict, input, output, cached, latency);
        } catch (CausalityContractException failure) {
            telemetry.modelReviewProviderCall(tier.name(), "contract_error", elapsed(started), null, null, null, null);
            throw failure;
        } catch (BenchmarkDispatchFence.BenchmarkDispatchClosedException closed) {
            throw closed;
        } catch (PaidBudgetBlockedException blocked) {
            throw blocked;
        } catch (ProviderCallException failure) {
            telemetry.modelReviewProviderCall(tier.name(), "provider_error", elapsed(started), null, null, null, null);
            throw failure;
        } catch (RuntimeException failure) {
            telemetry.modelReviewProviderCall(tier.name(), "provider_error", elapsed(started), null, null, null, null);
            throw new ProviderCallException(
                    "open model review call failed: " + failure.getClass().getSimpleName(), failure);
        }
    }

    private ModelReviewVerdict decodeOrRepair(
            PendingModelReview request,
            CausalAnalysisDetail analysis,
            String responseText,
            CausalModelTier tier,
            String model) {
        try {
            return acceptDecoded(request, analysis, responseText, decoder.apply(responseText), tier, model);
        } catch (ReviewSchemaException schema) {
            return repair(request, analysis, responseText, schema, tier, model);
        }
    }

    /**
     * Schema-valid verdicts still have to cite the dossier. An unknown id, a claim-direction mismatch,
     * or background knowledge above HYPOTHESIZED gets one semantic repair. Other contract failures do not.
     */
    private ModelReviewVerdict acceptDecoded(
            PendingModelReview request,
            CausalAnalysisDetail analysis,
            String responseText,
            ModelReviewVerdict verdict,
            CausalModelTier tier,
            String model) {
        if (verdict.finalAdjudication() == null || analysis == null) return verdict;
        try {
            checkContract(request, analysis, verdict);
            return verdict;
        } catch (CausalityContractException failure) {
            if (!SemanticRepairAudit.repairable(failure)) throw failure;
            var audit = SemanticRepairAudit.from(
                    verdict.finalAdjudication(), dossierEvidenceIds(analysis), failure.getMessage());
            if (audit.allowedEvidenceCount() == 0) throw audit.exception(false);
            return semanticRepair(request, analysis, responseText, verdict, audit, tier, model);
        }
    }

    private ModelReviewVerdict repair(
            PendingModelReview request,
            CausalAnalysisDetail analysis,
            String invalid,
            ReviewSchemaException schema,
            CausalModelTier tier,
            String model) {
        var version = promptVersion() + "+repair-v2";
        var durable = calls.beginAdditional(request.request(), version, model, clock.now());
        if (durable.state() == CausalModelReviewCallStore.State.COMPLETED) {
            try {
                return acceptDecoded(
                        request, analysis, durable.response(), decoder.apply(durable.response()), tier, model);
            } catch (ReviewSchemaException again) {
                throw exhausted(schema, again);
            }
        }
        if (durable.state() != CausalModelReviewCallStore.State.STARTED) throw schema;
        var started = System.nanoTime();
        try {
            var provider = provider(tier);
            var options = provider.getOptions().mutate().temperature(0.0);
            if (!model.isBlank()) options.model(model);
            BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.REVIEW, 0);
            var allowedEvidence = dossierEvidenceIds(analysis);
            var instruction = """
                    Do not reconsider the decision.
                    Return the same verdict using the required JSON schema.
                    Violations: %s
                    Evidence arrays must not all be empty. Cite at least one relevant id from this exact allow-list
                    across directionEvidenceIds, caseEvidenceIds or temporalEvidenceIds: %s.
                    If causal support is insufficient, keep LLM_UNRESOLVED/HYPOTHESIZED and cite the case facts
                    that were evaluated. Never invent an id and never turn missing support into LLM_ACCEPT.
                    """.formatted(
                            String.join("; ", schema.violations()), objectMapper.writeValueAsString(allowedEvidence));
            var response = callProvider(
                    request,
                    version,
                    tier,
                    provider,
                    new Prompt(
                            List.of(
                                    new SystemMessage(instruction + "\n\n" + resources.schema()),
                                    new UserMessage(repairUser(invalid, analysis))),
                            options.build()));
            if (response == null
                    || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                throw new ProviderCallException("provider returned no adjudication", null);
            }
            var usage = response.getMetadata() == null
                    ? null
                    : response.getMetadata().getUsage();
            var input = usage == null ? null : usage.getPromptTokens();
            var output = usage == null ? null : usage.getCompletionTokens();
            var cached = usage == null ? null : usage.getCacheReadInputTokens();
            var text = response.getResult().getOutput().getText();
            recordUsage(input, output);
            var latency = elapsed(started);
            calls.complete(request.request(), version, text, input, output, cached, latency, clock.now());
            telemetry.modelReviewProviderCall(
                    tier.name(), "repair", latency, input, output, cached, estimatedCost(tier, input, output));
            try {
                return acceptDecoded(request, analysis, text, decoder.apply(text), tier, model);
            } catch (ReviewSchemaException again) {
                throw exhausted(schema, again);
            }
        } catch (ReviewSchemaException failure) {
            throw failure;
        } catch (CausalityContractException failure) {
            throw failure;
        } catch (BenchmarkDispatchFence.BenchmarkDispatchClosedException closed) {
            throw closed;
        } catch (PaidBudgetBlockedException blocked) {
            throw blocked;
        } catch (ProviderCallException failure) {
            calls.failed(request.request(), version, ProviderFailureCode.classify(failure), clock.now());
            telemetry.modelReviewProviderCall(tier.name(), "provider_error", elapsed(started), null, null, null, null);
            throw failure;
        } catch (RuntimeException failure) {
            calls.failed(request.request(), version, ProviderFailureCode.classify(failure), clock.now());
            telemetry.modelReviewProviderCall(tier.name(), "provider_error", elapsed(started), null, null, null, null);
            throw new ProviderCallException(
                    "model review repair failed: " + failure.getClass().getSimpleName(), failure);
        }
    }

    private ModelReviewVerdict semanticRepair(
            PendingModelReview request,
            CausalAnalysisDetail analysis,
            String invalid,
            ModelReviewVerdict original,
            SemanticRepairAudit audit,
            CausalModelTier tier,
            String model) {
        var version = promptVersion() + "+semantic-v1";
        var durable = calls.beginAdditional(request.request(), version, model, clock.now());
        if (durable.state() == CausalModelReviewCallStore.State.COMPLETED) {
            return finishSemantic(request, analysis, durable.response(), original, audit);
        }
        if (durable.state() != CausalModelReviewCallStore.State.STARTED) throw audit.exception(true);
        calls.recordSemanticAudit(request.request(), version, auditJson(audit), clock.now());
        var started = System.nanoTime();
        try {
            var provider = provider(tier);
            var options = provider.getOptions().mutate().temperature(0.0);
            if (!model.isBlank()) options.model(model);
            BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.REVIEW, 0);
            var instruction = """
                    Repair the evidence contract. Normalize the verdict conservatively in a single response.
                    Do not make another attempt to establish causality.
                    Violations: %s
                    Allowed evidence ids, exact list: %s
                    Invalid evidence ids: %s
                    Catalog fingerprint: %s
                    Allowed id count: %d
                    Keep outcome, relationType, direction and evidenceLevel unchanged only when this does not
                    contradict Violations and every remaining id was already cited and is on this allow-list.
                    If no cited id is on the allow-list, return LLM_UNRESOLVED, evidenceLevel HYPOTHESIZED, direction UNRESOLVED and relationType null.
                    Do not borrow a different allow-list id to keep LLM_ACCEPT. Never invent an id. Never promote missing support to LLM_ACCEPT.
                    If the mechanism is background knowledge without case evidence, lower evidenceLevel to HYPOTHESIZED and outcome to LLM_UNRESOLVED.
                    """.formatted(
                            audit.violation(),
                            objectMapper.writeValueAsString(dossierEvidenceIds(analysis)),
                            objectMapper.writeValueAsString(audit.invalidEvidenceIds()),
                            audit.catalogFingerprint(),
                            audit.allowedEvidenceCount());
            var response = callProvider(
                    request,
                    version,
                    tier,
                    provider,
                    new Prompt(
                            List.of(
                                    new SystemMessage(instruction + "\n\n" + resources.schema()),
                                    new UserMessage(semanticUser(invalid, analysis, audit))),
                            options.build()));
            if (response == null
                    || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                throw new ProviderCallException("provider returned no adjudication", null);
            }
            var usage = response.getMetadata() == null
                    ? null
                    : response.getMetadata().getUsage();
            var input = usage == null ? null : usage.getPromptTokens();
            var output = usage == null ? null : usage.getCompletionTokens();
            var cached = usage == null ? null : usage.getCacheReadInputTokens();
            var text = response.getResult().getOutput().getText();
            recordUsage(input, output);
            var latency = elapsed(started);
            calls.complete(request.request(), version, text, input, output, cached, latency, clock.now());
            telemetry.modelReviewProviderCall(
                    tier.name(), "semantic-repair", latency, input, output, cached, estimatedCost(tier, input, output));
            return finishSemantic(request, analysis, text, original, audit);
        } catch (SemanticContractException failure) {
            throw failure;
        } catch (BenchmarkDispatchFence.BenchmarkDispatchClosedException closed) {
            throw closed;
        } catch (PaidBudgetBlockedException blocked) {
            throw blocked;
        } catch (ProviderCallException failure) {
            calls.failed(request.request(), version, ProviderFailureCode.classify(failure), clock.now());
            telemetry.modelReviewProviderCall(tier.name(), "provider_error", elapsed(started), null, null, null, null);
            throw failure;
        } catch (RuntimeException failure) {
            calls.failed(request.request(), version, ProviderFailureCode.classify(failure), clock.now());
            telemetry.modelReviewProviderCall(tier.name(), "provider_error", elapsed(started), null, null, null, null);
            throw new ProviderCallException(
                    "semantic contract repair failed: " + failure.getClass().getSimpleName(), failure);
        }
    }

    private static void recordUsage(Integer input, Integer output) {
        if (input == null || output == null) {
            BenchmarkDispatchFence.recordUnknownUsage();
        } else {
            BenchmarkDispatchFence.recordUsage(Math.max(0, input), Math.max(0, output));
        }
    }

    private ModelReviewVerdict finishSemantic(
            PendingModelReview request,
            CausalAnalysisDetail analysis,
            String text,
            ModelReviewVerdict original,
            SemanticRepairAudit audit) {
        ModelReviewVerdict verdict;
        try {
            verdict = decoder.apply(text);
        } catch (ReviewSchemaException schema) {
            return safeSemanticDowngrade(request, analysis, original, audit).orElseThrow(() -> audit.exception(true));
        }
        try {
            checkContract(request, analysis, verdict);
            return verdict;
        } catch (CausalityContractException again) {
            return safeSemanticDowngrade(request, analysis, original, audit).orElseThrow(() -> audit.exception(true));
        }
    }

    /**
     * A failed repair may only become a deterministic semantic result for the monotonic background-knowledge
     * downgrade. It can never create ACCEPT/REJECT or cite evidence that the provider did not already cite.
     */
    private Optional<ModelReviewVerdict> safeSemanticDowngrade(
            PendingModelReview request,
            CausalAnalysisDetail analysis,
            ModelReviewVerdict original,
            SemanticRepairAudit audit) {
        if (!"background knowledge without case evidence is HYPOTHESIZED".equals(audit.violation())
                || original.finalAdjudication() == null) return Optional.empty();
        var allowed = Set.copyOf(dossierEvidenceIds(analysis));
        var previous = original.finalAdjudication();
        var direction = allowed(previous.directionEvidenceIds(), allowed);
        var cases = allowed(previous.caseEvidenceIds(), allowed);
        var counter = allowed(previous.counterEvidenceIds(), allowed);
        var temporal = allowed(previous.temporalEvidenceIds(), allowed);
        var mechanisms = previous.mechanismSteps().stream()
                .map(step -> new FinalAdjudication.MechanismStep(
                        step.description(), step.supportBasis(), allowed(step.evidenceIds(), allowed)))
                .toList();
        var alternatives = previous.alternatives().stream()
                .map(item -> new FinalAdjudication.Alternative(
                        item.description(), item.plausibility(), allowed(item.evidenceIds(), allowed)))
                .toList();
        var cited = new ArrayList<String>();
        cited.addAll(direction);
        cited.addAll(cases);
        cited.addAll(counter);
        cited.addAll(temporal);
        mechanisms.forEach(step -> cited.addAll(step.evidenceIds()));
        alternatives.forEach(item -> cited.addAll(item.evidenceIds()));
        var evidence = cited.stream().distinct().sorted().toList();
        if (evidence.isEmpty()) return Optional.empty();
        var rationale = "Evidence contract safely downgraded after semantic repair exhaustion.";
        var finalVerdict = new FinalAdjudication(
                CausalModelReviewOutcome.LLM_UNRESOLVED,
                null,
                FinalAdjudication.EvidenceLevel.HYPOTHESIZED,
                FinalAdjudication.Direction.UNRESOLVED,
                direction,
                cases,
                counter,
                mechanisms,
                alternatives,
                previous.temporalAssessment(),
                temporal,
                rationale);
        var reasons = new ArrayList<>(original.reasonCodes());
        if (!reasons.contains("SAFE_SEMANTIC_DOWNGRADE")) reasons.add("SAFE_SEMANTIC_DOWNGRADE");
        var result = new ModelReviewVerdict(
                CausalModelReviewOutcome.LLM_UNRESOLVED,
                null,
                Math.min(original.confidence(), 0.2),
                reasons,
                evidence,
                previous.temporalAssessment().name(),
                "BACKGROUND_ONLY",
                "UNKNOWN",
                rationale,
                finalVerdict);
        checkContract(request, analysis, result);
        return Optional.of(result);
    }

    private static List<String> allowed(List<String> ids, Set<String> allowed) {
        return ids.stream().filter(allowed::contains).distinct().sorted().toList();
    }

    private void checkContract(PendingModelReview request, CausalAnalysisDetail analysis, ModelReviewVerdict verdict) {
        var pair = request.request();
        FinalAdjudicationContract.check(
                verdict.finalAdjudication(),
                pair.sourceEventId(),
                pair.targetEventId(),
                analysis.evidenceCatalog().stream()
                        .map(item -> new FinalAdjudicationContract.CitedEvidence(
                                item.evidenceId(), item.causeEventId(), item.effectEventId()))
                        .toList());
    }

    private String auditJson(SemanticRepairAudit audit) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("invalidEvidenceIds", audit.invalidEvidenceIds());
        payload.put("catalogFingerprint", audit.catalogFingerprint());
        payload.put("allowedEvidenceCount", audit.allowedEvidenceCount());
        return objectMapper.writeValueAsString(payload);
    }

    private String semanticUser(String invalid, CausalAnalysisDetail analysis, SemanticRepairAudit audit) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("invalidResponse", invalid);
        payload.put("allowedEvidenceIds", dossierEvidenceIds(analysis));
        payload.put("invalidEvidenceIds", audit.invalidEvidenceIds());
        payload.put("catalogFingerprint", audit.catalogFingerprint());
        payload.put("allowedEvidenceCount", audit.allowedEvidenceCount());
        return objectMapper.writeValueAsString(payload);
    }

    private static ReviewSchemaException exhausted(ReviewSchemaException first, ReviewSchemaException second) {
        var violations = new ArrayList<>(first.violations());
        violations.addAll(second.violations());
        return new ReviewSchemaException(violations);
    }

    private ChatModel provider(CausalModelTier tier) {
        return tier == CausalModelTier.TERRA ? terraChatModel.get() : chatModel.get();
    }

    private ChatResponse callProvider(
            PendingModelReview request, String promptVersion, CausalModelTier tier, ChatModel provider, Prompt prompt) {
        return callReviewProvider(
                request.request(),
                request.requestId(),
                request.attemptCount() + 1,
                promptVersion,
                tier,
                provider,
                prompt);
    }

    private ChatResponse callOpenProvider(
            OpenPendingModelReview request,
            String promptVersion,
            CausalModelTier tier,
            ChatModel provider,
            Prompt prompt) {
        return callReviewProvider(
                null, request.reviewId(), request.attemptCount() + 1, promptVersion, tier, provider, prompt);
    }

    private ChatResponse callReviewProvider(
            ModelReviewRequest review,
            UUID workItemId,
            int workflowAttempt,
            String promptVersion,
            CausalModelTier tier,
            ChatModel provider,
            Prompt prompt) {
        var stage = paidStage(tier);
        var kind = callKind(promptVersion);
        var workId = workItemId + ":" + promptVersion + ":" + workflowAttempt;
        Function<Prompt, ChatResponse> dispatch = outbound -> providerCalls.invoke(() -> tier == CausalModelTier.TERRA
                ? ProviderRouteAuditContext.call(
                        review, promptVersion, workId, workflowAttempt, kind, stage, () -> provider.call(outbound))
                : provider.call(outbound));
        if (provider instanceof TerraRoutingChatModel) return dispatch.apply(prompt);
        var budget = budgetRequest(stage, workId, workflowAttempt, kind, model(tier), prompt);
        return paidCalls.callWithOutputLimit(
                budget,
                maximum -> {
                    if (maximum == null) return dispatch.apply(prompt);
                    var options =
                            prompt.getOptions().mutate().maxTokens(maximum).build();
                    return dispatch.apply(new Prompt(prompt.getInstructions(), options));
                },
                LlmCausalModelAdjudicator::paidUsage);
    }

    private PaidCallRequest budgetRequest(
            PaidCallStage stage, String workId, int semanticAttempt, String kind, String model, Prompt prompt) {
        return new PaidCallRequest(
                stage,
                workId,
                semanticAttempt,
                1,
                kind,
                "openrouter",
                model,
                PaidCallRequest.inputUpperBound(prompt.getInstructions().stream()
                        .map(message -> message.getText())
                        .toArray(String[]::new)));
    }

    private static PaidCallStage paidStage(CausalModelTier tier) {
        return switch (tier) {
            case TERRA -> PaidCallStage.TERRA;
            case SOL -> PaidCallStage.SOL;
            case LUNA -> PaidCallStage.LUNA;
        };
    }

    private static String callKind(String promptVersion) {
        if (promptVersion.contains("semantic")) return "SEMANTIC_REPAIR";
        if (promptVersion.contains("repair")) return "SCHEMA_REPAIR";
        return "REVIEW";
    }

    private static PaidCallUsage paidUsage(ChatResponse response) {
        var usage = response == null || response.getMetadata() == null
                ? null
                : response.getMetadata().getUsage();
        if (usage == null || usage instanceof EmptyUsage) {
            return new PaidCallUsage(null, null, null);
        }
        return new PaidCallUsage(
                number(usage.getPromptTokens()),
                number(usage.getCompletionTokens()),
                usage.getCacheReadInputTokens(),
                response.getMetadata().getId());
    }

    private static Long number(Number value) {
        return value == null ? null : value.longValue();
    }

    @Override
    public String model(CausalModelTier tier) {
        return switch (tier) {
            case TERRA -> terraModel;
            case SOL -> solModel;
            case LUNA -> throw new IllegalArgumentException("Luna is not an adjudicator");
        };
    }

    @Override
    public String promptVersion() {
        return resources.promptVersion();
    }

    @Override
    public String schemaVersion() {
        return resources.schemaVersion();
    }

    private static long elapsed(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private Double estimatedCost(CausalModelTier tier, Integer inputTokens, Integer outputTokens) {
        if (inputTokens == null && outputTokens == null) return null;
        var inputRate = tier == CausalModelTier.TERRA ? terraInputCost : solInputCost;
        var outputRate = tier == CausalModelTier.TERRA ? terraOutputCost : solOutputCost;
        return ((inputTokens == null ? 0L : inputTokens.longValue()) * inputRate
                        + (outputTokens == null ? 0L : outputTokens.longValue()) * outputRate)
                / 1_000_000.0;
    }

    /** Identifiers only. The repair call must not receive article text or a fresh dossier. */
    private String repairUser(String invalid, CausalAnalysisDetail analysis) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("invalidResponse", invalid);
        payload.put("dossierEvidenceIds", dossierEvidenceIds(analysis));
        return objectMapper.writeValueAsString(payload);
    }

    static List<String> dossierEvidenceIds(CausalAnalysisDetail analysis) {
        if (analysis == null) return List.of();
        var ids = new ArrayList<String>();
        for (var item : analysis.evidenceCatalog()) {
            if (item.evidenceId() != null && !item.evidenceId().isBlank() && !ids.contains(item.evidenceId())) {
                ids.add(item.evidenceId());
            }
        }
        return List.copyOf(ids);
    }

    private String user(PendingModelReview request, CausalAnalysisDetail analysis) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tier", request.request().nextTier().name());
        var conflicts = CausalModelEscalationPolicy.CONFLICT_CODES;
        payload.put(
                "lunaValidationReasonCodes",
                request.escalationReasonCodes().stream()
                        .filter(code -> !conflicts.contains(code))
                        .toList());
        payload.put("lunaVerificationReport", objectMapper.readTree(request.verificationReportJson()));
        if (request.previousReview() != null) {
            payload.put("terraReview", request.previousReview());
            payload.put(
                    "terraConflictReasonCodes",
                    request.escalationReasonCodes().stream()
                            .filter(conflicts::contains)
                            .toList());
        }
        payload.put("analysis", analysis);
        return objectMapper.writeValueAsString(payload);
    }
}
