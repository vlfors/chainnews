package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.causalcontext.CausalAnalysisContextReader;
import dev.vlfors.chainnews.events.causalcontext.EventContextRequest;
import dev.vlfors.chainnews.events.causalcontext.EventContextResult;
import dev.vlfors.chainnews.events.causalcontext.RelationClaimEvidence;
import dev.vlfors.chainnews.events.causalcontext.ReviewerDossierRequest;
import dev.vlfors.chainnews.events.causalcontext.ReviewerDossierSnapshot;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/**
 * Executes the separately authorized run-final review of discovery-only adjacent path legs.
 * It never creates an end-to-end relation or changes online decisions: accepted reviews are an
 * in-memory overlay used only by {@link CausalBenchmarkFinalPathAudit} and are durably journalled
 * in the benchmark run directory after every completed role and leg.
 */
final class CausalBenchmarkFinalPathReviewExecutor {
    static final String CONTRACT = "final-path-leg-review-v5";
    private static final Set<String> LEGACY_CONTRACTS =
            Set.of("final-path-leg-review-v4", "final-path-leg-review-v3", "final-path-leg-review-v2");
    static final long MAXIMUM_CALLS_PER_UNFINISHED_LEG = 4L;
    private static final Set<String> ACCEPT_TYPES = Set.of("CAUSES", "CONTRIBUTES_TO");
    private static final Set<String> ACCEPT_LEVELS = Set.of("SUPPORTED", "REPORTED");

    private final DossierLoader dossiers;
    private final RoleReviewer reviewer;
    private final DispatchGate gate;
    private final Journal journal;
    private final ObjectMapper json;
    private final boolean usageRequired;

    CausalBenchmarkFinalPathReviewExecutor(
            DossierLoader dossiers,
            RoleReviewer reviewer,
            DispatchGate gate,
            Journal journal,
            ObjectMapper json,
            boolean usageRequired) {
        this.dossiers = Objects.requireNonNull(dossiers);
        this.reviewer = Objects.requireNonNull(reviewer);
        this.gate = Objects.requireNonNull(gate);
        this.journal = Objects.requireNonNull(journal);
        this.json = Objects.requireNonNull(json);
        this.usageRequired = usageRequired;
    }

    Prepared prepare(CausalBenchmarkFinalPathAudit.ReviewBatch batch) {
        Objects.requireNonNull(batch);
        if (!batch.required()) {
            var prepared = new Prepared(batch, List.of(), List.of(), 0);
            journal.save(new Execution(batch, "NOT_REQUIRED", null, List.of(), List.of(), List.of()).report());
            return prepared;
        }
        var restored = restore(batch, journal.load());
        var byKey = new LinkedHashMap<String, LegResult>();
        restored.results().forEach(result -> byKey.put(result.leg().key(), result));
        var preparedRows = new ArrayList<LegResult>();
        for (var leg : batch.legs()) {
            var previous = byKey.get(leg.key());
            if (previous != null && previous.dossier() != null) {
                preparedRows.add(previous);
            } else {
                preparedRows.add(new LegResult(leg, dossiers.load(leg), List.of(), null, null, "PENDING", null, null));
            }
        }
        var prepared = new Prepared(
                batch,
                List.copyOf(preparedRows),
                restored.calls(),
                maximumRemainingCalls(preparedRows, restored.calls()));
        journal.save(new Execution(batch, "PREPARED", null, preparedRows, reviewedLegs(preparedRows), restored.calls())
                .report());
        return prepared;
    }

    Prepared prepareFromJournal() {
        var raw = journal.load();
        if (raw.isEmpty()) throw new ReviewHalted("FINAL_PATH_CHECKPOINT_MISSING");
        return prepare(parseBatch(raw));
    }

    Execution execute(CausalBenchmarkFinalPathAudit.ReviewBatch batch) {
        return execute(prepare(batch));
    }

    Execution execute(Prepared prepared) {
        Objects.requireNonNull(prepared);
        var batch = prepared.batch();
        if (!batch.required()) {
            return new Execution(batch, "NOT_REQUIRED", null, List.of(), List.of(), List.of());
        }
        var states = new LinkedHashMap<String, LegResult>();
        prepared.results().forEach(result -> states.put(result.leg().key(), result));
        var calls = new ArrayList<>(prepared.calls());
        String stopReason = null;
        for (var leg : batch.legs()) {
            var state = states.get(leg.key());
            if ("COMPLETED".equals(state.status())) continue;
            try {
                var decisions = new ArrayList<>(state.decisions());
                state = ensureDecision(batch, states, calls, state, decisions, Role.LUNA, List.of());
                state = ensureDecision(batch, states, calls, state, decisions, Role.TERRA, List.of());
                var luna = decision(decisions, Role.LUNA);
                var terra = decision(decisions, Role.TERRA);
                var finalDecision = consensus(luna, terra);
                if (finalDecision == null) {
                    state = ensureDecision(batch, states, calls, state, decisions, Role.SOL, List.of(luna, terra));
                    finalDecision = decision(decisions, Role.SOL);
                }
                var reviewId = "final-path:" + finalDecision.callId();
                state = new LegResult(
                        leg, state.dossier(), List.copyOf(decisions), finalDecision, reviewId, "COMPLETED", null, null);
                states.put(leg.key(), state);
                save(batch, "RUNNING", null, ordered(batch, states), calls);
            } catch (ReviewHalted halted) {
                if (stopReason == null || CausalBenchmarkRunGovernor.isGlobal(halted.reason())) {
                    stopReason = halted.reason();
                }
                var current = states.get(leg.key());
                states.put(
                        leg.key(),
                        new LegResult(
                                leg,
                                current.dossier(),
                                current.decisions(),
                                current.finalDecision(),
                                current.reviewId(),
                                "TECHNICAL_BLOCKED",
                                halted.reason(),
                                current.pendingRole(),
                                current.pendingEvidenceRepair()));
                if (CausalBenchmarkRunGovernor.isGlobal(halted.reason())) break;
            } catch (ReviewContractFailure failure) {
                var current = states.get(leg.key());
                var unresolved = unresolvedProviderResponse(current, calls, failure);
                if (unresolved != null) {
                    states.put(leg.key(), unresolved);
                    save(batch, "RUNNING", null, ordered(batch, states), calls);
                    continue;
                }
                var reason = "FINAL_PATH_REVIEW_REVIEWCONTRACTFAILURE";
                if (stopReason == null) stopReason = reason;
                states.put(
                        leg.key(),
                        new LegResult(
                                leg,
                                current.dossier(),
                                current.decisions(),
                                current.finalDecision(),
                                current.reviewId(),
                                "TECHNICAL_BLOCKED",
                                safeMessage(failure),
                                current.pendingRole(),
                                current.pendingEvidenceRepair()));
            } catch (RuntimeException failure) {
                var reason = "FINAL_PATH_REVIEW_"
                        + failure.getClass().getSimpleName().toUpperCase();
                if (stopReason == null) stopReason = reason;
                var current = states.get(leg.key());
                states.put(
                        leg.key(),
                        new LegResult(
                                leg,
                                current.dossier(),
                                current.decisions(),
                                current.finalDecision(),
                                current.reviewId(),
                                "TECHNICAL_BLOCKED",
                                safeMessage(failure),
                                current.pendingRole(),
                                current.pendingEvidenceRepair()));
            }
        }
        var results = ordered(batch, states);
        var reviewed = reviewedLegs(results);
        var execution = stopReason == null && results.stream().allMatch(row -> "COMPLETED".equals(row.status()))
                ? "COMPLETED"
                : "PARTIAL_TECHNICAL_STOP";
        var completed = new Execution(
                batch, execution, stopReason, List.copyOf(results), List.copyOf(reviewed), List.copyOf(calls));
        journal.save(completed.report());
        return completed;
    }

    /**
     * A paid response that reached the checkpoint but violates the output contract is a terminal unresolved
     * decision for this leg. It must not be paid for again and must not abort unrelated legs in the batch.
     * Contract failures before a provider response is durably known still fail the batch closed.
     */
    private static LegResult unresolvedProviderResponse(
            LegResult current, List<ProviderCall> calls, ReviewContractFailure failure) {
        var role = current.pendingRole();
        if (role == null) return null;
        var saved = calls.stream()
                .filter(call -> call.legKey().equals(current.leg().key())
                        && call.role() == role
                        && call.kind() == CallKind.DECISION)
                .reduce((left, right) -> right)
                .orElse(null);
        if (saved == null) return null;
        var decision = new Decision(
                saved.callId(),
                role,
                "DEFER",
                null,
                "HYPOTHESIZED",
                0.0,
                List.of("REVIEW_CONTRACT_FAILURE"),
                List.of(),
                "The provider response could not be used: " + safeMessage(failure),
                StructuredAssessment.unresolved());
        var decisions = new ArrayList<>(current.decisions());
        decisions.add(decision);
        return new LegResult(
                current.leg(),
                current.dossier(),
                List.copyOf(decisions),
                decision,
                "final-path:" + saved.callId(),
                "COMPLETED",
                safeMessage(failure),
                null);
    }

    private LegResult ensureDecision(
            CausalBenchmarkFinalPathAudit.ReviewBatch batch,
            Map<String, LegResult> states,
            List<ProviderCall> calls,
            LegResult state,
            List<Decision> decisions,
            Role role,
            List<Decision> prior) {
        var existing = decisions.stream()
                .filter(item -> item.role() == role)
                .findFirst()
                .orElse(null);
        if (existing != null) return state;
        if (state.pendingRole() != null && state.pendingRole() != role) {
            throw new ReviewHalted("FINAL_PATH_CHECKPOINT_ROLE_MISMATCH");
        }
        var legKey = state.leg().key();
        var savedResponse = calls.stream()
                .filter(call -> call.legKey().equals(legKey) && call.role() == role && call.kind() == CallKind.DECISION)
                .reduce((left, right) -> right)
                .orElse(null);
        var dispatched = false;
        if (state.pendingRole() == role && savedResponse == null) {
            throw new ReviewHalted("FINAL_PATH_PROVIDER_OUTCOME_UNKNOWN");
        }
        if (savedResponse == null) {
            // Run every local/deadline/budget admission before recording provider intent. A refusal here proves
            // that no provider request was sent, so a later run may safely try again with new authorization.
            gate.beforeCall(role, state.leg());
            state = new LegResult(
                    state.leg(), state.dossier(), List.copyOf(decisions), null, null, "IN_PROGRESS", null, role);
            states.put(state.leg().key(), state);
            save(batch, "RUNNING", null, ordered(batch, states), calls);
            savedResponse = dispatch(role, state.dossier(), prior);
            calls.add(savedResponse);
            save(batch, "RUNNING", null, ordered(batch, states), calls);
            dispatched = true;
        }
        if (dispatched) recordUsage(role, state.dossier(), savedResponse);
        validateStoredResponse(savedResponse, "final-path decision");
        Decision decoded;
        try {
            decoded = decode(role, state.dossier(), savedResponse.response());
        } catch (EvidenceCitationFailure citationFailure) {
            decoded = repairEvidence(batch, states, calls, state, role, savedResponse, citationFailure);
        }
        decisions.add(decoded);
        state = new LegResult(
                state.leg(), state.dossier(), List.copyOf(decisions), null, null, "IN_PROGRESS", null, null);
        states.put(state.leg().key(), state);
        save(batch, "RUNNING", null, ordered(batch, states), calls);
        return state;
    }

    private ProviderCall dispatch(Role role, Dossier dossier, List<Decision> prior) {
        var response = reviewer.review(role, dossier, prior);
        if (response == null) throw new ReviewHalted("FINAL_PATH_PROVIDER_OUTCOME_UNKNOWN");
        return new ProviderCall(
                response.callId(),
                dossier.leg().key(),
                role,
                response.provider(),
                response.model(),
                response.body() == null ? "" : response.body(),
                response.inputTokens(),
                response.outputTokens(),
                response.cachedInputTokens(),
                CallKind.DECISION);
    }

    private Decision repairEvidence(
            CausalBenchmarkFinalPathAudit.ReviewBatch batch,
            Map<String, LegResult> states,
            List<ProviderCall> calls,
            LegResult state,
            Role role,
            ProviderCall originalCall,
            EvidenceCitationFailure citationFailure) {
        var legKey = state.leg().key();
        var savedRepair = calls.stream()
                .filter(call -> call.legKey().equals(legKey) && call.kind() == CallKind.EVIDENCE_REPAIR)
                .reduce((left, right) -> right)
                .orElse(null);
        var dispatched = false;
        if (savedRepair != null && savedRepair.role() != role) {
            throw new ReviewContractFailure("the single evidence-repair allowance was already used by another role");
        }
        if (savedRepair != null && !citationFailure.originalDecision().callId().equals(savedRepair.repairsCallId())) {
            throw new ReviewContractFailure("the saved evidence repair belongs to another decision call");
        }
        if (state.pendingEvidenceRepair() && state.pendingRole() == role && savedRepair == null) {
            throw new ReviewHalted("FINAL_PATH_PROVIDER_OUTCOME_UNKNOWN");
        }
        if (savedRepair == null) {
            gate.beforeCall(role, state.leg());
            var pending = new LegResult(
                    state.leg(), state.dossier(), state.decisions(), null, null, "IN_PROGRESS", null, role, true);
            states.put(legKey, pending);
            save(batch, "RUNNING", null, ordered(batch, states), calls);
            savedRepair = dispatchRepair(
                    role,
                    state.dossier(),
                    citationFailure.originalDecision(),
                    citationFailure.invalidEvidenceIds(),
                    originalCall.model());
            calls.add(savedRepair);
            save(batch, "RUNNING", null, ordered(batch, states), calls);
            dispatched = true;
        }
        if (dispatched) recordUsage(role, state.dossier(), savedRepair);
        validateStoredResponse(savedRepair, "evidence repair");
        require(originalCall.model().equals(savedRepair.model()), "evidence repair must use the original role model");
        return applyEvidenceRepair(
                state.dossier(),
                citationFailure.originalDecision(),
                citationFailure.invalidEvidenceIds(),
                savedRepair.response());
    }

    private ProviderCall dispatchRepair(
            Role role,
            Dossier dossier,
            Decision originalDecision,
            List<String> invalidEvidenceIds,
            String originalModel) {
        var response = reviewer.repairEvidence(role, dossier, originalDecision, invalidEvidenceIds, originalModel);
        if (response == null) throw new ReviewHalted("FINAL_PATH_PROVIDER_OUTCOME_UNKNOWN");
        return new ProviderCall(
                response.callId(),
                dossier.leg().key(),
                role,
                response.provider(),
                response.model(),
                response.body() == null ? "" : response.body(),
                response.inputTokens(),
                response.outputTokens(),
                response.cachedInputTokens(),
                CallKind.EVIDENCE_REPAIR,
                originalDecision.callId());
    }

    private void validateStoredResponse(ProviderCall call, String purpose) {
        if (call.responseBody().isBlank()) {
            throw new ReviewContractFailure("provider returned an empty " + purpose);
        }
        if (usageRequired
                && (call.inputTokens() == null || call.outputTokens() == null || call.cachedInputTokens() == null)) {
            throw new ReviewHalted("FINAL_PATH_PROVIDER_USAGE_MISSING");
        }
    }

    private void recordUsage(Role role, Dossier dossier, ProviderCall call) {
        if (call.inputTokens() != null && call.outputTokens() != null) {
            gate.afterCall(role, dossier.leg(), call.response());
        }
    }

    private Decision decode(Role expectedRole, Dossier dossier, ModelResponse response) {
        final JsonNode root;
        try {
            root = json.readTree(response.body());
        } catch (RuntimeException invalid) {
            throw new ReviewContractFailure("final-path response is not JSON", invalid);
        }
        require(root.isObject(), "final-path response must be an object");
        var role = requiredText(root, "role");
        require(expectedRole.name().equals(role), "response role does not match requested role");
        var outcome = requiredText(root, "outcome");
        require(Set.of("ACCEPT", "REJECT", "DEFER").contains(outcome), "invalid outcome");
        var relationType = nullableText(root, "relationType");
        var evidenceLevel = requiredText(root, "evidenceLevel");
        require(Set.of("SUPPORTED", "REPORTED", "HYPOTHESIZED").contains(evidenceLevel), "invalid evidenceLevel");
        require(root.path("confidence").isNumber(), "confidence must be a number");
        var confidence = root.path("confidence").asDouble();
        require(confidence >= 0.0 && confidence <= 1.0, "confidence must be between 0 and 1");
        var reasonCodes = textArray(root, "reasonCodes", false);
        var evidenceIds = textArray(root, "evidenceIds", true);
        var rationale = requiredText(root, "rationale");
        var assessment = structuredAssessment(root.path("structuredAssessment"));
        var decision = new Decision(
                response.callId(),
                expectedRole,
                outcome,
                relationType,
                evidenceLevel,
                confidence,
                reasonCodes,
                evidenceIds,
                rationale,
                assessment);
        if ("ACCEPT".equals(outcome)) {
            require(
                    relationType != null && ACCEPT_TYPES.contains(relationType),
                    "ACCEPT requires CAUSES or CONTRIBUTES_TO");
            require(ACCEPT_LEVELS.contains(evidenceLevel), "ACCEPT requires SUPPORTED or REPORTED");
        } else {
            require(relationType == null, outcome + " requires relationType=null");
            require("HYPOTHESIZED".equals(evidenceLevel), outcome + " requires HYPOTHESIZED evidence");
        }
        var allowedEvidence = dossier.allowedEvidenceIds();
        var invalidEvidenceIds = evidenceIds.stream()
                .filter(id -> !allowedEvidence.contains(id))
                .distinct()
                .toList();
        if (!invalidEvidenceIds.isEmpty()) {
            throw new EvidenceCitationFailure(
                    "response cites evidence outside the dossier", decision, invalidEvidenceIds);
        }
        validateEvidenceContract(dossier, decision);
        return decision;
    }

    private Decision applyEvidenceRepair(
            Dossier dossier, Decision originalDecision, List<String> invalidEvidenceIds, ModelResponse repairResponse) {
        final JsonNode root;
        try {
            root = json.readTree(repairResponse.body());
        } catch (RuntimeException invalid) {
            throw new ReviewContractFailure("evidence repair is not JSON", invalid);
        }
        require(root.isObject(), "evidence repair must be an object");
        require(
                root.size() == 2 && root.has("originalCallId") && root.has("replacements"),
                "evidence repair may contain only originalCallId and replacements");
        require(
                originalDecision.callId().equals(requiredText(root, "originalCallId")),
                "evidence repair references another decision");
        var replacementsNode = root.path("replacements");
        require(replacementsNode.isArray(), "evidence repair replacements must be an array");
        var replacements = new LinkedHashMap<String, String>();
        replacementsNode.forEach(item -> {
            require(
                    item.isObject() && item.size() == 2 && item.has("invalid") && item.has("corrected"),
                    "each evidence replacement may contain only invalid and corrected");
            var invalid = requiredText(item, "invalid");
            var corrected = requiredText(item, "corrected");
            require(
                    replacements.putIfAbsent(invalid, corrected) == null,
                    "evidence repair contains a duplicate invalid ID");
        });
        require(
                replacements.keySet().equals(Set.copyOf(invalidEvidenceIds)),
                "evidence repair must replace every and only invalid ID");
        require(
                dossier.allowedEvidenceIds().containsAll(replacements.values()),
                "evidence repair cites evidence outside the dossier");
        var repairedIds = originalDecision.evidenceIds().stream()
                .map(id -> replacements.getOrDefault(id, id))
                .toList();
        require(
                repairedIds.size() == originalDecision.evidenceIds().size(),
                "evidence repair must preserve citation cardinality");
        var repaired = new Decision(
                originalDecision.callId(),
                originalDecision.role(),
                originalDecision.outcome(),
                originalDecision.relationType(),
                originalDecision.evidenceLevel(),
                originalDecision.confidence(),
                originalDecision.reasonCodes(),
                repairedIds,
                originalDecision.rationale(),
                originalDecision.structuredAssessment().replaceEvidence(replacements));
        validateEvidenceContract(dossier, repaired);
        return repaired;
    }

    private static void validateEvidenceContract(Dossier dossier, Decision decision) {
        require(
                dossier.allowedEvidenceIds().containsAll(decision.evidenceIds()),
                "response cites evidence outside the dossier");
        var assessment = decision.structuredAssessment();
        require(
                dossier.allowedEvidenceIds().containsAll(assessment.specializedEvidenceIds()),
                "structured assessment cites evidence outside the dossier");
        require(
                decision.evidenceIds().containsAll(assessment.specializedEvidenceIds()),
                "structured assessment evidence must also appear in evidenceIds");
        if ("ACCEPT".equals(decision.outcome())) {
            require(
                    decision.evidenceIds().stream().anyMatch(dossier.sourceEvidenceIds()::contains),
                    "ACCEPT must cite source-event evidence");
            require(
                    decision.evidenceIds().stream().anyMatch(dossier.targetEvidenceIds()::contains),
                    "ACCEPT must cite target-event evidence");
            require(
                    assessment.supportsAccept(),
                    "ACCEPT requires grounded endpoints, ordered time, a concrete continuous mechanism, "
                            + "and no evidenced contradiction or material alternative");
        } else if ("REJECT".equals(decision.outcome())) {
            require(
                    assessment.supportsReject(),
                    "REJECT requires a contradicted causal dimension or an evidenced contradiction");
        } else {
            require(
                    assessment.supportsDefer(),
                    "DEFER requires a named unknown material dimension or an evidenced material alternative");
        }
    }

    private static Decision consensus(Decision luna, Decision terra) {
        if (!luna.outcome().equals(terra.outcome())) return null;
        if ("ACCEPT".equals(luna.outcome()) && !Objects.equals(luna.relationType(), terra.relationType())) return null;
        var evidenceLevel = "ACCEPT".equals(luna.outcome())
                ? strongerLevel(luna.evidenceLevel(), terra.evidenceLevel())
                : "HYPOTHESIZED";
        var evidence = new TreeSet<String>();
        evidence.addAll(luna.evidenceIds());
        evidence.addAll(terra.evidenceIds());
        var reasons = new TreeSet<String>();
        reasons.addAll(luna.reasonCodes());
        reasons.addAll(terra.reasonCodes());
        return new Decision(
                terra.callId(),
                Role.TERRA,
                luna.outcome(),
                luna.relationType(),
                evidenceLevel,
                Math.min(luna.confidence(), terra.confidence()),
                List.copyOf(reasons),
                List.copyOf(evidence),
                "Independent Luna and Terra decisions agree. Terra rationale: " + terra.rationale(),
                terra.structuredAssessment());
    }

    private static String strongerLevel(String left, String right) {
        return "SUPPORTED".equals(left) && "SUPPORTED".equals(right) ? "SUPPORTED" : "REPORTED";
    }

    static Map<String, Object> disagreementMatrix(List<Decision> priorDecisions) {
        var luna = priorDecisions.stream()
                .filter(decision -> decision.role() == Role.LUNA)
                .findFirst()
                .orElseThrow(() -> new ReviewContractFailure("Sol arbitration is missing Luna decision"));
        var terra = priorDecisions.stream()
                .filter(decision -> decision.role() == Role.TERRA)
                .findFirst()
                .orElseThrow(() -> new ReviewContractFailure("Sol arbitration is missing Terra decision"));
        var fields = new LinkedHashMap<String, Object>();
        addDisagreement(fields, "outcome", luna.outcome(), terra.outcome());
        addDisagreement(fields, "relationType", luna.relationType(), terra.relationType());
        addDisagreement(
                fields,
                "sourceGrounding",
                luna.structuredAssessment().sourceGrounding().name(),
                terra.structuredAssessment().sourceGrounding().name());
        addDisagreement(
                fields,
                "targetGrounding",
                luna.structuredAssessment().targetGrounding().name(),
                terra.structuredAssessment().targetGrounding().name());
        addDisagreement(
                fields,
                "temporalOrder",
                luna.structuredAssessment().temporalOrder().name(),
                terra.structuredAssessment().temporalOrder().name());
        addDisagreement(
                fields,
                "concreteMechanism",
                luna.structuredAssessment().concreteMechanism().name(),
                terra.structuredAssessment().concreteMechanism().name());
        addDisagreement(
                fields,
                "carrierContinuity",
                luna.structuredAssessment().carrierContinuity().name(),
                terra.structuredAssessment().carrierContinuity().name());
        addDisagreement(
                fields,
                "contradiction",
                luna.structuredAssessment().contradiction().name(),
                terra.structuredAssessment().contradiction().name());
        addDisagreement(
                fields,
                "materialAlternative",
                luna.structuredAssessment().materialAlternative().name(),
                terra.structuredAssessment().materialAlternative().name());
        return Map.of("roles", List.of("LUNA", "TERRA"), "fields", Map.copyOf(fields));
    }

    private static void addDisagreement(Map<String, Object> fields, String field, Object luna, Object terra) {
        if (Objects.equals(luna, terra)) return;
        var values = new LinkedHashMap<String, Object>();
        values.put("LUNA", luna);
        values.put("TERRA", terra);
        fields.put(field, values);
    }

    private void save(
            CausalBenchmarkFinalPathAudit.ReviewBatch batch,
            String execution,
            String stopReason,
            List<LegResult> results,
            List<ProviderCall> calls) {
        journal.save(new Execution(batch, execution, stopReason, List.copyOf(results), List.of(), List.copyOf(calls))
                .report());
    }

    private static Decision decision(List<Decision> decisions, Role role) {
        return decisions.stream()
                .filter(item -> item.role() == role)
                .findFirst()
                .orElseThrow(() -> new ReviewContractFailure("missing " + role + " decision"));
    }

    private static List<LegResult> ordered(
            CausalBenchmarkFinalPathAudit.ReviewBatch batch, Map<String, LegResult> states) {
        return batch.legs().stream()
                .map(leg -> Objects.requireNonNull(states.get(leg.key()), "missing final-path state for " + leg.key()))
                .toList();
    }

    private static List<CausalBenchmarkFinalPathAudit.ReviewedLeg> reviewedLegs(List<LegResult> results) {
        return results.stream()
                .filter(result -> "COMPLETED".equals(result.status()))
                .map(result -> new CausalBenchmarkFinalPathAudit.ReviewedLeg(
                        result.leg().causeEventId(),
                        result.leg().effectEventId(),
                        result.reviewId(),
                        result.finalDecision().outcome(),
                        result.finalDecision().evidenceLevel()))
                .toList();
    }

    private static long maximumRemainingCalls(List<LegResult> results, List<ProviderCall> calls) {
        long remaining = 0;
        for (var result : results) {
            if ("COMPLETED".equals(result.status())) continue;
            var repairUsed = calls.stream()
                    .anyMatch(call ->
                            call.legKey().equals(result.leg().key()) && call.kind() == CallKind.EVIDENCE_REPAIR);
            var luna = result.decisions().stream()
                    .filter(item -> item.role() == Role.LUNA)
                    .findFirst()
                    .orElse(null);
            var terra = result.decisions().stream()
                    .filter(item -> item.role() == Role.TERRA)
                    .findFirst()
                    .orElse(null);
            var sol = result.decisions().stream()
                    .filter(item -> item.role() == Role.SOL)
                    .findFirst()
                    .orElse(null);
            if (luna != null && terra != null) {
                if (consensus(luna, terra) != null || sol != null) continue;
                if (!hasSavedDecision(calls, result.leg().key(), Role.SOL)) remaining++;
                if (!repairUsed) remaining++;
                continue;
            }
            if (luna == null && !hasSavedDecision(calls, result.leg().key(), Role.LUNA)) remaining++;
            if (terra == null && !hasSavedDecision(calls, result.leg().key(), Role.TERRA)) remaining++;
            if (!hasSavedDecision(calls, result.leg().key(), Role.SOL)) remaining++;
            if (!repairUsed) remaining++;
        }
        return remaining;
    }

    private static boolean hasSavedDecision(List<ProviderCall> calls, String legKey, Role role) {
        return calls.stream()
                .anyMatch(call ->
                        call.legKey().equals(legKey) && call.role() == role && call.kind() == CallKind.DECISION);
    }

    private Execution restore(CausalBenchmarkFinalPathAudit.ReviewBatch batch, Map<String, Object> raw) {
        if (raw.isEmpty()) return new Execution(batch, "NEW", null, List.of(), List.of(), List.of());
        require(supportedContract(raw.get("contract")), "checkpoint contract does not match");
        require(
                batch.fingerprint().equals(String.valueOf(raw.get("batchFingerprint"))),
                "checkpoint path-plan fingerprint does not match");
        var results =
                objects(raw.get("results")).stream().map(this::parseLegResult).toList();
        var calls = objects(raw.get("providerCalls")).stream()
                .map(this::parseProviderCall)
                .toList();
        return new Execution(
                batch,
                String.valueOf(raw.getOrDefault("execution", "RESTORED")),
                nullable(raw.get("stopReason")),
                results,
                reviewedLegs(results),
                calls);
    }

    private CausalBenchmarkFinalPathAudit.ReviewBatch parseBatch(Map<String, Object> raw) {
        require(supportedContract(raw.get("contract")), "checkpoint contract does not match");
        var legs = objects(raw.get("legs")).stream().map(this::parseLeg).toList();
        var batch = new CausalBenchmarkFinalPathAudit.ReviewBatch(legs);
        require(
                batch.fingerprint().equals(String.valueOf(raw.get("batchFingerprint"))),
                "checkpoint path-plan fingerprint does not match");
        return batch;
    }

    private LegResult parseLegResult(Map<String, Object> row) {
        var dossier = row.get("dossier") instanceof Map<?, ?> raw ? parseDossier(cast(raw)) : null;
        var finalDecision = row.get("finalDecision") instanceof Map<?, ?> raw ? parseDecision(cast(raw)) : null;
        var pending = nullable(row.get("pendingRole"));
        return new LegResult(
                parseLeg(object(row.get("leg"))),
                dossier,
                objects(row.get("decisions")).stream().map(this::parseDecision).toList(),
                finalDecision,
                nullable(row.get("reviewId")),
                String.valueOf(row.get("status")),
                nullable(row.get("failure")),
                pending == null ? null : Role.valueOf(pending),
                Boolean.TRUE.equals(row.get("pendingEvidenceRepair")));
    }

    private CausalBenchmarkFinalPathAudit.ReviewLeg parseLeg(Map<String, Object> row) {
        return new CausalBenchmarkFinalPathAudit.ReviewLeg(
                UUID.fromString(String.valueOf(row.get("causeEventId"))),
                UUID.fromString(String.valueOf(row.get("effectEventId"))),
                String.valueOf(row.get("evidenceReference")),
                String.valueOf(row.get("evidenceSource")),
                String.valueOf(row.get("evidenceKind")),
                strings(row.get("requestedByPairs")));
    }

    private Dossier parseDossier(Map<String, Object> row) {
        return new Dossier(
                parseLeg(object(row.get("leg"))),
                parseEvent(object(row.get("source"))),
                parseEvent(object(row.get("target"))),
                objects(row.get("relationEvidence")).stream()
                        .map(this::parseRelationEvidence)
                        .toList(),
                objects(row.get("articleContexts")).stream()
                        .map(this::parseArticleContext)
                        .toList(),
                object(row.get("discovery")),
                nullable(row.get("dossierFingerprint")));
    }

    private EventSnapshot parseEvent(Map<String, Object> row) {
        return new EventSnapshot(
                UUID.fromString(String.valueOf(row.get("eventId"))),
                nullable(row.get("eventType")),
                nullable(row.get("timeStart")),
                nullable(row.get("timeEndExclusive")),
                objects(row.get("evidence")).stream().map(this::parseEvidence).toList());
    }

    private Evidence parseEvidence(Map<String, Object> row) {
        return new Evidence(
                String.valueOf(row.get("evidenceId")),
                UUID.fromString(String.valueOf(row.get("eventId"))),
                nullable(row.get("publisher")),
                nullable(row.get("publishedAt")),
                String.valueOf(row.get("statement")),
                uuid(row.get("articleId")),
                nullable(row.get("language")),
                nullable(row.get("provenanceFingerprint")));
    }

    private RelationEvidence parseRelationEvidence(Map<String, Object> row) {
        return new RelationEvidence(
                String.valueOf(row.get("evidenceId")),
                UUID.fromString(String.valueOf(row.get("claimId"))),
                UUID.fromString(String.valueOf(row.get("causeEventId"))),
                UUID.fromString(String.valueOf(row.get("effectEventId"))),
                UUID.fromString(String.valueOf(row.get("articleId"))),
                nullable(row.get("publisher")),
                nullable(row.get("publishedAt")),
                nullable(row.get("kind")),
                nullable(row.get("cue")),
                nullable(row.get("attribution")),
                nullable(row.get("mechanism")),
                String.valueOf(row.get("quote")),
                nullable(row.get("bindingState")),
                Boolean.TRUE.equals(row.get("canonical")));
    }

    private ArticleContext parseArticleContext(Map<String, Object> row) {
        return new ArticleContext(
                String.valueOf(row.get("evidenceId")),
                UUID.fromString(String.valueOf(row.get("articleId"))),
                nullable(row.get("publisher")),
                nullable(row.get("publishedAt")),
                String.valueOf(row.get("title")),
                String.valueOf(row.get("excerpt")),
                strings(row.get("endpointEvidenceIds")),
                strings(row.get("relationEvidenceIds")));
    }

    private Decision parseDecision(Map<String, Object> row) {
        var outcome = String.valueOf(row.get("outcome"));
        return new Decision(
                String.valueOf(row.get("callId")),
                Role.valueOf(String.valueOf(row.get("role"))),
                outcome,
                nullable(row.get("relationType")),
                String.valueOf(row.get("evidenceLevel")),
                number(row.get("confidence")).doubleValue(),
                strings(row.get("reasonCodes")),
                strings(row.get("evidenceIds")),
                String.valueOf(row.get("rationale")),
                row.get("structuredAssessment") instanceof Map<?, ?> raw
                        ? parseStructuredAssessment(cast(raw))
                        : StructuredAssessment.legacy(outcome));
    }

    private ProviderCall parseProviderCall(Map<String, Object> row) {
        var kind = nullable(row.get("callKind"));
        return new ProviderCall(
                String.valueOf(row.get("callId")),
                String.valueOf(row.get("legKey")),
                Role.valueOf(String.valueOf(row.get("role"))),
                String.valueOf(row.get("provider")),
                String.valueOf(row.get("model")),
                String.valueOf(row.get("responseBody")),
                longNumber(row.get("inputTokens")),
                longNumber(row.get("outputTokens")),
                longNumber(row.get("cachedInputTokens")),
                kind == null ? CallKind.DECISION : CallKind.valueOf(kind),
                nullable(row.get("repairsCallId")));
    }

    private static boolean supportedContract(Object value) {
        var contract = String.valueOf(value);
        return CONTRACT.equals(contract) || LEGACY_CONTRACTS.contains(contract);
    }

    private static List<Map<String, Object>> objects(Object value) {
        if (!(value instanceof Collection<?> items)) return List.of();
        return items.stream()
                .map(CausalBenchmarkFinalPathReviewExecutor::object)
                .toList();
    }

    private static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?> map)) throw new ReviewContractFailure("checkpoint object is missing");
        return cast(map);
    }

    private static Map<String, Object> cast(Map<?, ?> map) {
        var result = new LinkedHashMap<String, Object>();
        map.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    private static List<String> strings(Object value) {
        if (!(value instanceof Collection<?> items)) return List.of();
        return items.stream().map(String::valueOf).toList();
    }

    private static String nullable(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static UUID uuid(Object value) {
        return value == null ? null : UUID.fromString(String.valueOf(value));
    }

    private static Number number(Object value) {
        if (value instanceof Number number) return number;
        throw new ReviewContractFailure("checkpoint number is missing");
    }

    private static Long longNumber(Object value) {
        return value == null ? null : number(value).longValue();
    }

    private static List<String> textArray(JsonNode root, String field, boolean mayBeEmpty) {
        var node = root.path(field);
        require(node.isArray(), field + " must be an array");
        var values = new ArrayList<String>();
        node.forEach(item -> {
            require(item.isTextual() && !item.asString().isBlank(), field + " contains an invalid value");
            values.add(item.asString());
        });
        require(mayBeEmpty || !values.isEmpty(), field + " must not be empty");
        return List.copyOf(values);
    }

    private static StructuredAssessment structuredAssessment(JsonNode node) {
        require(node.isObject(), "structuredAssessment must be an object");
        var sourceGrounding = finding(node, "sourceGrounding");
        var targetGrounding = finding(node, "targetGrounding");
        var temporalOrder = finding(node, "temporalOrder");
        var concreteMechanism = finding(node, "concreteMechanism");
        var carrierContinuity = finding(node, "carrierContinuity");
        var contradiction = opposingFinding(node, "contradiction");
        var materialAlternative = opposingFinding(node, "materialAlternative");
        var contradictionEvidenceIds = textArray(node, "contradictionEvidenceIds", true);
        var materialAlternativeEvidenceIds = textArray(node, "materialAlternativeEvidenceIds", true);
        require(
                contradiction != OpposingFinding.PRESENT || !contradictionEvidenceIds.isEmpty(),
                "a present contradiction requires dossier evidence");
        require(
                materialAlternative != OpposingFinding.PRESENT || !materialAlternativeEvidenceIds.isEmpty(),
                "a present material alternative requires dossier evidence");
        require(
                contradiction == OpposingFinding.PRESENT || contradictionEvidenceIds.isEmpty(),
                "contradiction evidence is allowed only when contradiction is PRESENT");
        require(
                materialAlternative == OpposingFinding.PRESENT || materialAlternativeEvidenceIds.isEmpty(),
                "alternative evidence is allowed only when materialAlternative is PRESENT");
        return new StructuredAssessment(
                sourceGrounding,
                targetGrounding,
                temporalOrder,
                concreteMechanism,
                carrierContinuity,
                contradiction,
                materialAlternative,
                contradictionEvidenceIds,
                materialAlternativeEvidenceIds);
    }

    private static StructuredAssessment parseStructuredAssessment(Map<String, Object> row) {
        return new StructuredAssessment(
                Finding.valueOf(String.valueOf(row.get("sourceGrounding"))),
                Finding.valueOf(String.valueOf(row.get("targetGrounding"))),
                Finding.valueOf(String.valueOf(row.get("temporalOrder"))),
                Finding.valueOf(String.valueOf(row.get("concreteMechanism"))),
                Finding.valueOf(String.valueOf(row.get("carrierContinuity"))),
                OpposingFinding.valueOf(String.valueOf(row.get("contradiction"))),
                OpposingFinding.valueOf(String.valueOf(row.get("materialAlternative"))),
                strings(row.get("contradictionEvidenceIds")),
                strings(row.get("materialAlternativeEvidenceIds")));
    }

    private static Finding finding(JsonNode node, String field) {
        var value = requiredText(node, field);
        try {
            return Finding.valueOf(value);
        } catch (IllegalArgumentException invalid) {
            throw new ReviewContractFailure(field + " must be SUPPORTED, CONTRADICTED, or UNKNOWN", invalid);
        }
    }

    private static OpposingFinding opposingFinding(JsonNode node, String field) {
        var value = requiredText(node, field);
        try {
            return OpposingFinding.valueOf(value);
        } catch (IllegalArgumentException invalid) {
            throw new ReviewContractFailure(field + " must be PRESENT, ABSENT, or UNKNOWN", invalid);
        }
    }

    private static String requiredText(JsonNode root, String field) {
        var value = nullableText(root, field);
        require(value != null && !value.isBlank(), field + " must not be null or blank");
        return value;
    }

    private static String nullableText(JsonNode root, String field) {
        var value = root.get(field);
        if (value == null || value.isNull()) return null;
        require(value.isTextual(), field + " must be a string or null");
        return value.asString();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new ReviewContractFailure(message);
    }

    private static String safeMessage(Throwable failure) {
        var message = failure.getMessage();
        return failure.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }

    enum Role {
        LUNA,
        TERRA,
        SOL
    }

    enum CallKind {
        DECISION,
        EVIDENCE_REPAIR
    }

    interface DossierLoader {
        Dossier load(CausalBenchmarkFinalPathAudit.ReviewLeg leg);
    }

    interface RoleReviewer {
        ModelResponse review(Role role, Dossier dossier, List<Decision> priorDecisions);

        default ModelResponse repairEvidence(
                Role role, Dossier dossier, Decision originalDecision, List<String> invalidEvidenceIds) {
            throw new ReviewContractFailure("evidence repair is not supported by this reviewer");
        }

        default ModelResponse repairEvidence(
                Role role,
                Dossier dossier,
                Decision originalDecision,
                List<String> invalidEvidenceIds,
                String originalModel) {
            return repairEvidence(role, dossier, originalDecision, invalidEvidenceIds);
        }
    }

    interface DispatchGate {
        void beforeCall(Role role, CausalBenchmarkFinalPathAudit.ReviewLeg leg);

        default void afterCall(Role role, CausalBenchmarkFinalPathAudit.ReviewLeg leg, ModelResponse response) {}

        static DispatchGate open() {
            return (role, leg) -> {};
        }
    }

    interface Journal {
        void save(Map<String, Object> report);

        default Map<String, Object> load() {
            return Map.of();
        }

        static Journal none() {
            return report -> {};
        }
    }

    record ModelResponse(
            String callId,
            String provider,
            String model,
            String body,
            Long inputTokens,
            Long outputTokens,
            Long cachedInputTokens) {
        ModelResponse {
            Objects.requireNonNull(callId);
            Objects.requireNonNull(provider);
            Objects.requireNonNull(model);
        }
    }

    enum Finding {
        SUPPORTED,
        CONTRADICTED,
        UNKNOWN
    }

    enum OpposingFinding {
        PRESENT,
        ABSENT,
        UNKNOWN
    }

    record StructuredAssessment(
            Finding sourceGrounding,
            Finding targetGrounding,
            Finding temporalOrder,
            Finding concreteMechanism,
            Finding carrierContinuity,
            OpposingFinding contradiction,
            OpposingFinding materialAlternative,
            List<String> contradictionEvidenceIds,
            List<String> materialAlternativeEvidenceIds) {
        StructuredAssessment {
            Objects.requireNonNull(sourceGrounding);
            Objects.requireNonNull(targetGrounding);
            Objects.requireNonNull(temporalOrder);
            Objects.requireNonNull(concreteMechanism);
            Objects.requireNonNull(carrierContinuity);
            Objects.requireNonNull(contradiction);
            Objects.requireNonNull(materialAlternative);
            contradictionEvidenceIds = List.copyOf(contradictionEvidenceIds);
            materialAlternativeEvidenceIds = List.copyOf(materialAlternativeEvidenceIds);
        }

        static StructuredAssessment unresolved() {
            return new StructuredAssessment(
                    Finding.UNKNOWN,
                    Finding.UNKNOWN,
                    Finding.UNKNOWN,
                    Finding.UNKNOWN,
                    Finding.UNKNOWN,
                    OpposingFinding.UNKNOWN,
                    OpposingFinding.UNKNOWN,
                    List.of(),
                    List.of());
        }

        static StructuredAssessment legacy(String outcome) {
            if ("ACCEPT".equals(outcome)) {
                return new StructuredAssessment(
                        Finding.SUPPORTED,
                        Finding.SUPPORTED,
                        Finding.SUPPORTED,
                        Finding.SUPPORTED,
                        Finding.SUPPORTED,
                        OpposingFinding.ABSENT,
                        OpposingFinding.ABSENT,
                        List.of(),
                        List.of());
            }
            if ("REJECT".equals(outcome)) {
                return new StructuredAssessment(
                        Finding.SUPPORTED,
                        Finding.SUPPORTED,
                        Finding.SUPPORTED,
                        Finding.CONTRADICTED,
                        Finding.UNKNOWN,
                        OpposingFinding.UNKNOWN,
                        OpposingFinding.UNKNOWN,
                        List.of(),
                        List.of());
            }
            return unresolved();
        }

        boolean supportsAccept() {
            return sourceGrounding == Finding.SUPPORTED
                    && targetGrounding == Finding.SUPPORTED
                    && temporalOrder == Finding.SUPPORTED
                    && concreteMechanism == Finding.SUPPORTED
                    && carrierContinuity == Finding.SUPPORTED
                    && contradiction == OpposingFinding.ABSENT
                    && materialAlternative == OpposingFinding.ABSENT;
        }

        boolean supportsReject() {
            return sourceGrounding == Finding.CONTRADICTED
                    || targetGrounding == Finding.CONTRADICTED
                    || temporalOrder == Finding.CONTRADICTED
                    || concreteMechanism == Finding.CONTRADICTED
                    || carrierContinuity == Finding.CONTRADICTED
                    || contradiction == OpposingFinding.PRESENT;
        }

        boolean supportsDefer() {
            return sourceGrounding == Finding.UNKNOWN
                    || targetGrounding == Finding.UNKNOWN
                    || temporalOrder == Finding.UNKNOWN
                    || concreteMechanism == Finding.UNKNOWN
                    || carrierContinuity == Finding.UNKNOWN
                    || contradiction == OpposingFinding.UNKNOWN
                    || materialAlternative == OpposingFinding.UNKNOWN
                    || materialAlternative == OpposingFinding.PRESENT;
        }

        Set<String> specializedEvidenceIds() {
            var result = new HashSet<>(contradictionEvidenceIds);
            result.addAll(materialAlternativeEvidenceIds);
            return Set.copyOf(result);
        }

        StructuredAssessment replaceEvidence(Map<String, String> replacements) {
            return new StructuredAssessment(
                    sourceGrounding,
                    targetGrounding,
                    temporalOrder,
                    concreteMechanism,
                    carrierContinuity,
                    contradiction,
                    materialAlternative,
                    contradictionEvidenceIds.stream()
                            .map(id -> replacements.getOrDefault(id, id))
                            .toList(),
                    materialAlternativeEvidenceIds.stream()
                            .map(id -> replacements.getOrDefault(id, id))
                            .toList());
        }

        Map<String, Object> report() {
            var row = new LinkedHashMap<String, Object>();
            row.put("sourceGrounding", sourceGrounding.name());
            row.put("targetGrounding", targetGrounding.name());
            row.put("temporalOrder", temporalOrder.name());
            row.put("concreteMechanism", concreteMechanism.name());
            row.put("carrierContinuity", carrierContinuity.name());
            row.put("contradiction", contradiction.name());
            row.put("materialAlternative", materialAlternative.name());
            row.put("contradictionEvidenceIds", contradictionEvidenceIds);
            row.put("materialAlternativeEvidenceIds", materialAlternativeEvidenceIds);
            return row;
        }
    }

    record Decision(
            String callId,
            Role role,
            String outcome,
            String relationType,
            String evidenceLevel,
            double confidence,
            List<String> reasonCodes,
            List<String> evidenceIds,
            String rationale,
            StructuredAssessment structuredAssessment) {
        Decision {
            reasonCodes = List.copyOf(reasonCodes);
            evidenceIds = List.copyOf(evidenceIds);
            Objects.requireNonNull(structuredAssessment);
        }

        Map<String, Object> report() {
            var row = new LinkedHashMap<String, Object>();
            row.put("callId", callId);
            row.put("role", role.name());
            row.put("outcome", outcome);
            row.put("relationType", relationType);
            row.put("evidenceLevel", evidenceLevel);
            row.put("confidence", confidence);
            row.put("reasonCodes", reasonCodes);
            row.put("evidenceIds", evidenceIds);
            row.put("rationale", rationale);
            row.put("structuredAssessment", structuredAssessment.report());
            return row;
        }
    }

    record ProviderCall(
            String callId,
            String legKey,
            Role role,
            String provider,
            String model,
            String responseBody,
            Long inputTokens,
            Long outputTokens,
            Long cachedInputTokens,
            CallKind kind,
            String repairsCallId) {
        ProviderCall {
            Objects.requireNonNull(callId);
            Objects.requireNonNull(legKey);
            Objects.requireNonNull(role);
            Objects.requireNonNull(provider);
            Objects.requireNonNull(model);
            Objects.requireNonNull(responseBody);
            Objects.requireNonNull(kind);
            if (kind == CallKind.EVIDENCE_REPAIR && (repairsCallId == null || repairsCallId.isBlank())) {
                throw new IllegalArgumentException("evidence repair must reference its original decision call");
            }
            if (kind == CallKind.DECISION && repairsCallId != null) {
                throw new IllegalArgumentException("a decision call cannot repair another call");
            }
        }

        ProviderCall(
                String callId,
                String legKey,
                Role role,
                String provider,
                String model,
                String responseBody,
                Long inputTokens,
                Long outputTokens,
                Long cachedInputTokens) {
            this(
                    callId,
                    legKey,
                    role,
                    provider,
                    model,
                    responseBody,
                    inputTokens,
                    outputTokens,
                    cachedInputTokens,
                    CallKind.DECISION,
                    null);
        }

        ProviderCall(
                String callId,
                String legKey,
                Role role,
                String provider,
                String model,
                String responseBody,
                Long inputTokens,
                Long outputTokens,
                Long cachedInputTokens,
                CallKind kind) {
            this(
                    callId,
                    legKey,
                    role,
                    provider,
                    model,
                    responseBody,
                    inputTokens,
                    outputTokens,
                    cachedInputTokens,
                    kind,
                    null);
        }

        ModelResponse response() {
            return new ModelResponse(
                    callId, provider, model, responseBody, inputTokens, outputTokens, cachedInputTokens);
        }

        Map<String, Object> report() {
            var row = new LinkedHashMap<String, Object>();
            row.put("callId", callId);
            row.put("legKey", legKey);
            row.put("role", role.name());
            row.put("callKind", kind.name());
            row.put("repairsCallId", repairsCallId);
            row.put("provider", provider);
            row.put("model", model);
            row.put("responseBody", responseBody);
            row.put("inputTokens", inputTokens);
            row.put("outputTokens", outputTokens);
            row.put("cachedInputTokens", cachedInputTokens);
            return row;
        }
    }

    record Evidence(
            String evidenceId,
            UUID eventId,
            String publisher,
            String publishedAt,
            String statement,
            UUID articleId,
            String language,
            String provenanceFingerprint) {
        Evidence {
            Objects.requireNonNull(evidenceId);
            Objects.requireNonNull(eventId);
            Objects.requireNonNull(statement);
        }

        Evidence(String evidenceId, UUID eventId, String publisher, String publishedAt, String statement) {
            this(evidenceId, eventId, publisher, publishedAt, statement, null, null, null);
        }

        Map<String, Object> report() {
            var row = new LinkedHashMap<String, Object>();
            row.put("evidenceId", evidenceId);
            row.put("eventId", eventId);
            row.put("publisher", publisher);
            row.put("publishedAt", publishedAt);
            row.put("statement", statement);
            row.put("articleId", articleId);
            row.put("language", language);
            row.put("provenanceFingerprint", provenanceFingerprint);
            return row;
        }
    }

    record RelationEvidence(
            String evidenceId,
            UUID claimId,
            UUID causeEventId,
            UUID effectEventId,
            UUID articleId,
            String publisher,
            String publishedAt,
            String kind,
            String cue,
            String attribution,
            String mechanism,
            String quote,
            String bindingState,
            boolean canonical) {
        RelationEvidence {
            Objects.requireNonNull(evidenceId);
            Objects.requireNonNull(claimId);
            Objects.requireNonNull(causeEventId);
            Objects.requireNonNull(effectEventId);
            Objects.requireNonNull(articleId);
            Objects.requireNonNull(quote);
        }

        static RelationEvidence from(RelationClaimEvidence claim) {
            return new RelationEvidence(
                    claim.claimId().toString(),
                    claim.claimId(),
                    claim.causeEventId(),
                    claim.effectEventId(),
                    claim.articleId(),
                    claim.publisherKey(),
                    claim.publishedAt().toString(),
                    claim.kind(),
                    claim.cue(),
                    claim.attribution(),
                    claim.mechanism(),
                    claim.quote(),
                    claim.bindingState(),
                    claim.canonical());
        }

        Map<String, Object> report() {
            var row = new LinkedHashMap<String, Object>();
            row.put("evidenceId", evidenceId);
            row.put("claimId", claimId);
            row.put("causeEventId", causeEventId);
            row.put("effectEventId", effectEventId);
            row.put("articleId", articleId);
            row.put("publisher", publisher);
            row.put("publishedAt", publishedAt);
            row.put("kind", kind);
            row.put("cue", cue);
            row.put("attribution", attribution);
            row.put("mechanism", mechanism);
            row.put("quote", quote);
            row.put("bindingState", bindingState);
            row.put("canonical", canonical);
            return row;
        }
    }

    record ArticleContext(
            String evidenceId,
            UUID articleId,
            String publisher,
            String publishedAt,
            String title,
            String excerpt,
            List<String> endpointEvidenceIds,
            List<String> relationEvidenceIds) {
        ArticleContext {
            Objects.requireNonNull(evidenceId);
            Objects.requireNonNull(articleId);
            Objects.requireNonNull(title);
            Objects.requireNonNull(excerpt);
            endpointEvidenceIds = List.copyOf(endpointEvidenceIds);
            relationEvidenceIds = List.copyOf(relationEvidenceIds);
            if (excerpt.isBlank()) throw new IllegalArgumentException("article excerpt must not be blank");
        }

        Map<String, Object> report() {
            var row = new LinkedHashMap<String, Object>();
            row.put("evidenceId", evidenceId);
            row.put("articleId", articleId);
            row.put("publisher", publisher);
            row.put("publishedAt", publishedAt);
            row.put("title", title);
            row.put("excerpt", excerpt);
            row.put("endpointEvidenceIds", endpointEvidenceIds);
            row.put("relationEvidenceIds", relationEvidenceIds);
            return row;
        }
    }

    record EventSnapshot(
            UUID eventId, String eventType, String timeStart, String timeEndExclusive, List<Evidence> evidence) {
        EventSnapshot {
            evidence = List.copyOf(evidence);
            if (evidence.isEmpty()) throw new ReviewContractFailure("final-path Event has no case evidence");
        }

        Map<String, Object> report() {
            var row = new LinkedHashMap<String, Object>();
            row.put("eventId", eventId);
            row.put("eventType", eventType);
            row.put("timeStart", timeStart);
            row.put("timeEndExclusive", timeEndExclusive);
            row.put("evidence", evidence.stream().map(Evidence::report).toList());
            return row;
        }
    }

    record Dossier(
            CausalBenchmarkFinalPathAudit.ReviewLeg leg,
            EventSnapshot source,
            EventSnapshot target,
            List<RelationEvidence> relationEvidence,
            List<ArticleContext> articleContexts,
            Map<String, Object> discovery,
            String dossierFingerprint) {
        Dossier {
            Objects.requireNonNull(leg);
            Objects.requireNonNull(source);
            Objects.requireNonNull(target);
            relationEvidence = List.copyOf(relationEvidence);
            articleContexts = List.copyOf(articleContexts);
            discovery = Collections.unmodifiableMap(new LinkedHashMap<>(discovery));
            if (!leg.causeEventId().equals(source.eventId())
                    || !leg.effectEventId().equals(target.eventId())) {
                throw new IllegalArgumentException("dossier endpoints do not match the review leg");
            }
            if (relationEvidence.stream()
                    .anyMatch(evidence -> !Set.of(leg.causeEventId(), leg.effectEventId())
                            .containsAll(Set.of(evidence.causeEventId(), evidence.effectEventId())))) {
                throw new IllegalArgumentException("relation evidence belongs to another Event pair");
            }
        }

        Dossier(
                CausalBenchmarkFinalPathAudit.ReviewLeg leg,
                EventSnapshot source,
                EventSnapshot target,
                Map<String, Object> discovery) {
            this(leg, source, target, List.of(), List.of(), discovery, null);
        }

        Dossier(
                CausalBenchmarkFinalPathAudit.ReviewLeg leg,
                EventSnapshot source,
                EventSnapshot target,
                List<RelationEvidence> relationEvidence,
                Map<String, Object> discovery,
                String dossierFingerprint) {
            this(leg, source, target, relationEvidence, List.of(), discovery, dossierFingerprint);
        }

        Set<String> sourceEvidenceIds() {
            return source.evidence().stream().map(Evidence::evidenceId).collect(Collectors.toSet());
        }

        Set<String> targetEvidenceIds() {
            return target.evidence().stream().map(Evidence::evidenceId).collect(Collectors.toSet());
        }

        Set<String> allowedEvidenceIds() {
            var result = new HashSet<>(sourceEvidenceIds());
            result.addAll(targetEvidenceIds());
            relationEvidence.stream().map(RelationEvidence::evidenceId).forEach(result::add);
            articleContexts.stream().map(ArticleContext::evidenceId).forEach(result::add);
            return Set.copyOf(result);
        }

        Map<String, Object> report() {
            var row = new LinkedHashMap<String, Object>();
            row.put("contract", CONTRACT);
            row.put("leg", leg.report());
            row.put("source", source.report());
            row.put("target", target.report());
            row.put(
                    "relationEvidence",
                    relationEvidence.stream().map(RelationEvidence::report).toList());
            row.put(
                    "articleContexts",
                    articleContexts.stream().map(ArticleContext::report).toList());
            row.put("discovery", discovery);
            row.put("dossierFingerprint", dossierFingerprint);
            return row;
        }
    }

    record LegResult(
            CausalBenchmarkFinalPathAudit.ReviewLeg leg,
            Dossier dossier,
            List<Decision> decisions,
            Decision finalDecision,
            String reviewId,
            String status,
            String failure,
            Role pendingRole,
            boolean pendingEvidenceRepair) {
        LegResult {
            decisions = List.copyOf(decisions);
        }

        LegResult(
                CausalBenchmarkFinalPathAudit.ReviewLeg leg,
                Dossier dossier,
                List<Decision> decisions,
                Decision finalDecision,
                String reviewId,
                String status,
                String failure,
                Role pendingRole) {
            this(leg, dossier, decisions, finalDecision, reviewId, status, failure, pendingRole, false);
        }

        static LegResult blocked(CausalBenchmarkFinalPathAudit.ReviewLeg leg, String failure) {
            return new LegResult(leg, null, List.of(), null, null, "TECHNICAL_BLOCKED", failure, null);
        }

        Map<String, Object> report() {
            var row = new LinkedHashMap<String, Object>();
            row.put("leg", leg.report());
            row.put("dossier", dossier == null ? null : dossier.report());
            row.put("decisions", decisions.stream().map(Decision::report).toList());
            row.put("finalDecision", finalDecision == null ? null : finalDecision.report());
            row.put("reviewId", reviewId);
            row.put("status", status);
            row.put("failure", failure);
            row.put("pendingRole", pendingRole == null ? null : pendingRole.name());
            row.put("pendingEvidenceRepair", pendingEvidenceRepair);
            return row;
        }
    }

    record Prepared(
            CausalBenchmarkFinalPathAudit.ReviewBatch batch,
            List<LegResult> results,
            List<ProviderCall> calls,
            long maximumRemainingCalls) {
        Prepared {
            results = List.copyOf(results);
            calls = List.copyOf(calls);
            if (maximumRemainingCalls < 0) throw new IllegalArgumentException("remaining calls must not be negative");
        }
    }

    record Execution(
            CausalBenchmarkFinalPathAudit.ReviewBatch batch,
            String execution,
            String stopReason,
            List<LegResult> results,
            List<CausalBenchmarkFinalPathAudit.ReviewedLeg> reviewedLegs,
            List<ProviderCall> calls) {
        Execution {
            results = List.copyOf(results);
            reviewedLegs = List.copyOf(reviewedLegs);
            calls = List.copyOf(calls);
        }

        Map<String, Object> report() {
            var rows = results.stream().map(LegResult::report).toList();
            var report = new LinkedHashMap<>(batch.report(execution, rows, stopReason));
            report.put("contract", CONTRACT);
            report.put(
                    "completedLegCount",
                    results.stream()
                            .filter(row -> "COMPLETED".equals(row.status()))
                            .count());
            report.put(
                    "confirmedLegCount",
                    reviewedLegs.stream()
                            .filter(CausalBenchmarkFinalPathAudit.ReviewedLeg::confirmed)
                            .count());
            report.put(
                    "rejectedLegCount",
                    reviewedLegs.stream()
                            .filter(row -> row.state() == CausalBenchmarkFinalPathAudit.LegState.REJECTED)
                            .count());
            report.put(
                    "unresolvedLegCount",
                    reviewedLegs.stream()
                            .filter(row -> row.state() == CausalBenchmarkFinalPathAudit.LegState.UNRESOLVED)
                            .count());
            report.put(
                    "contractFailureLegCount",
                    results.stream()
                            .filter(row -> "COMPLETED".equals(row.status()) && row.failure() != null)
                            .count());
            report.put("maximumRemainingCalls", maximumRemainingCalls(results, calls));
            report.put(
                    "evidenceRepairCallCount",
                    calls.stream()
                            .filter(call -> call.kind() == CallKind.EVIDENCE_REPAIR)
                            .count());
            report.put("providerCalls", calls.stream().map(ProviderCall::report).toList());
            return report;
        }
    }

    static final class JdbcDossierLoader implements DossierLoader {
        private static final int MAXIMUM_ARTICLE_CONTEXTS = 3;
        private static final int MAXIMUM_ARTICLE_EXCERPT_CHARACTERS = 1_400;
        private static final int ARTICLE_CONTEXT_MARGIN = 280;

        private final JdbcClient db;
        private final CausalAnalysisContextReader context;

        JdbcDossierLoader(JdbcClient db, CausalAnalysisContextReader context) {
            this.db = Objects.requireNonNull(db);
            this.context = Objects.requireNonNull(context);
        }

        @Override
        public Dossier load(CausalBenchmarkFinalPathAudit.ReviewLeg leg) {
            var request = new ReviewerDossierRequest(request(leg.causeEventId()), request(leg.effectEventId()));
            var found = context.readDossiers(List.of(request));
            if (found.size() != 1) {
                throw new ReviewContractFailure("final-path atomic dossier is missing");
            }
            var snapshot = found.getFirst();
            if (snapshot.source().status() != EventContextResult.Status.FOUND
                    || snapshot.target().status() != EventContextResult.Status.FOUND) {
                throw new ReviewContractFailure("final-path Event context is not current and complete");
            }
            return new Dossier(
                    leg,
                    snapshot(snapshot.source()),
                    snapshot(snapshot.target()),
                    relationEvidence(snapshot),
                    articleContexts(snapshot),
                    discovery(leg),
                    snapshot.dossierFingerprint());
        }

        private EventContextRequest request(UUID eventId) {
            return db.sql("""
                    SELECT event_facts_version, membership_version FROM candidate_event_facts WHERE event_id=:id
                    """)
                    .param("id", eventId)
                    .query((row, number) -> new EventContextRequest(
                            eventId, row.getLong("event_facts_version"), row.getLong("membership_version")))
                    .single();
        }

        private static EventSnapshot snapshot(EventContextResult result) {
            var facts = result.facts();
            var evidence = result.evidence().items().stream()
                    .map(item -> new Evidence(
                            item.mentionId().toString(),
                            facts.eventId(),
                            item.publisher(),
                            item.publishedAt().toString(),
                            item.statement(),
                            item.articleId(),
                            item.language(),
                            item.provenanceFingerprint()))
                    .toList();
            return new EventSnapshot(
                    facts.eventId(),
                    facts.eventType(),
                    facts.timeStart() == null ? null : facts.timeStart().toString(),
                    facts.timeEndExclusive() == null
                            ? null
                            : facts.timeEndExclusive().toString(),
                    evidence);
        }

        private static List<RelationEvidence> relationEvidence(ReviewerDossierSnapshot snapshot) {
            return snapshot.relationClaims().claims().stream()
                    .map(RelationEvidence::from)
                    .toList();
        }

        private List<ArticleContext> articleContexts(ReviewerDossierSnapshot snapshot) {
            var seeds = new LinkedHashMap<UUID, ArticleSeed>();
            addEndpointEvidence(seeds, snapshot.source());
            addEndpointEvidence(seeds, snapshot.target());
            for (var claim : snapshot.relationClaims().claims()) {
                var seed = seeds.computeIfAbsent(claim.articleId(), ignored -> new ArticleSeed());
                seed.relationEvidenceIds.add(claim.claimId().toString());
                seed.references.add(new TextReference(claim.startOffset(), claim.endOffset(), claim.quote()));
            }
            if (seeds.isEmpty()) return List.of();
            return db
                    .sql("""
                    SELECT id, publisher, published_at, title, content
                    FROM articles WHERE id IN (:ids)
                    """)
                    .param("ids", seeds.keySet())
                    .query((row, number) -> {
                        var articleId = row.getObject("id", UUID.class);
                        var seed = seeds.get(articleId);
                        return new RankedArticleContext(
                                new ArticleContext(
                                        "article:" + articleId,
                                        articleId,
                                        row.getString("publisher"),
                                        row.getObject("published_at", OffsetDateTime.class)
                                                .toInstant()
                                                .toString(),
                                        row.getString("title"),
                                        excerpt(row.getString("content"), seed.references),
                                        seed.endpointEvidenceIds,
                                        seed.relationEvidenceIds),
                                seed.supportCount());
                    })
                    .list()
                    .stream()
                    .sorted(Comparator.comparingInt(RankedArticleContext::supportCount)
                            .reversed()
                            .thenComparing(row -> row.context().articleId()))
                    .limit(MAXIMUM_ARTICLE_CONTEXTS)
                    .map(RankedArticleContext::context)
                    .toList();
        }

        private static void addEndpointEvidence(Map<UUID, ArticleSeed> seeds, EventContextResult context) {
            context.evidence().items().forEach(item -> {
                var seed = seeds.computeIfAbsent(item.articleId(), ignored -> new ArticleSeed());
                seed.endpointEvidenceIds.add(item.mentionId().toString());
                seed.references.add(new TextReference(item.startOffset(), item.endOffset(), item.statement()));
            });
        }

        private static String excerpt(String content, List<TextReference> references) {
            var ranges = new ArrayList<TextRange>();
            for (var reference : references) {
                var start = reference.startOffset();
                var end = reference.endOffset();
                if (start == null || end == null || start < 0 || end > content.length() || start >= end) {
                    start = content.indexOf(reference.text());
                    end = start < 0 ? -1 : start + reference.text().length();
                }
                if (start >= 0)
                    ranges.add(new TextRange(
                            Math.max(0, start - ARTICLE_CONTEXT_MARGIN),
                            Math.min(content.length(), end + ARTICLE_CONTEXT_MARGIN)));
            }
            ranges.sort(Comparator.comparingInt(TextRange::start));
            var merged = new ArrayList<TextRange>();
            for (var range : ranges) {
                if (merged.isEmpty() || range.start() > merged.getLast().end()) {
                    merged.add(range);
                } else {
                    var previous = merged.removeLast();
                    merged.add(new TextRange(previous.start(), Math.max(previous.end(), range.end())));
                }
            }
            if (merged.isEmpty()) {
                return compact(content.substring(0, Math.min(content.length(), MAXIMUM_ARTICLE_EXCERPT_CHARACTERS)));
            }
            var result = new StringBuilder();
            for (var range : merged) {
                var separator = result.isEmpty() ? "" : " … ";
                var remaining = MAXIMUM_ARTICLE_EXCERPT_CHARACTERS - result.length() - separator.length();
                if (remaining <= 0) break;
                result.append(separator)
                        .append(content, range.start(), Math.min(range.end(), range.start() + remaining));
            }
            return compact(result.toString());
        }

        private static String compact(String value) {
            return value.replaceAll("\\s+", " ").strip();
        }

        private static final class ArticleSeed {
            private final List<String> endpointEvidenceIds = new ArrayList<>();
            private final List<String> relationEvidenceIds = new ArrayList<>();
            private final List<TextReference> references = new ArrayList<>();

            private int supportCount() {
                return endpointEvidenceIds.size() + relationEvidenceIds.size();
            }
        }

        private record TextReference(Integer startOffset, Integer endOffset, String text) {}

        private record TextRange(int start, int end) {}

        private record RankedArticleContext(ArticleContext context, int supportCount) {}

        private Map<String, Object> discovery(CausalBenchmarkFinalPathAudit.ReviewLeg leg) {
            return db.sql("""
                    SELECT selection_status, origin, rank, reason_codes::text AS reason_codes
                    FROM candidate_selection_results
                    WHERE source_event_id=:source AND target_event_id=:target
                    ORDER BY created_at DESC LIMIT 1
                    """)
                    .param("source", leg.causeEventId())
                    .param("target", leg.effectEventId())
                    .query((row, number) -> {
                        var result = new LinkedHashMap<String, Object>();
                        result.put("selectionStatus", row.getString("selection_status"));
                        result.put("origin", row.getString("origin"));
                        result.put("rank", row.getObject("rank") == null ? null : row.getInt("rank"));
                        result.put("reasonCodes", row.getString("reason_codes"));
                        return (Map<String, Object>) result;
                    })
                    .optional()
                    .orElseGet(() -> Map.of("status", "DISCOVERY_METADATA_MISSING"));
        }
    }

    static final class SpringAiRoleReviewer implements RoleReviewer {
        private static final String SYSTEM = """
                CHAINNEWS_FINAL_PATH_LEG_REVIEW_V3
                You assess exactly one directed adjacent causal leg between two canonical events.
                This is not semantic-similarity scoring and not an end-to-end path compression task.
                Decide whether the source event caused or materially contributed to the target event.
                Use only the supplied case evidence. Endpoint evidence includes article identity so statements from
                the same article can be interpreted together. articleContexts contains bounded excerpts around the
                supplied endpoint facts; it is context, not an automatic causal claim. relationEvidence contains
                exact article-grounded claims or propositions for this Event pair, including direction, mechanism,
                quote, and binding state.
                A non-canonical pending proposition is reviewable case evidence, not an already proven relation.
                Discovery origin and rank explain retrieval only and never prove causality. Background knowledge may
                explain a mechanism but cannot by itself justify ACCEPT. Co-occurrence, shared topic, or compatible
                event types are insufficient.
                A case-grounded implicit inference is allowed when the cited source and target facts, temporal order,
                and a concrete mechanism jointly support the directed contribution and material alternatives do not
                make the conclusion indeterminate. An explicit sentence saying that A caused B is not required and
                its absence alone is never a reason to DEFER. Different places do not break continuity when the case
                evidence follows the same causal carrier, such as a commodity, shipment, company, network, system,
                or physical process, from source to target. A material alternative or contradiction must cite the
                supplied dossier evidence; an unsupported possible explanation is not material case evidence.
                Terra is independent and receives no Luna decision. Sol is called only after a Luna/Terra conflict,
                receives both prior decisions plus disagreementMatrix, and must resolve the listed disagreements.

                Return one JSON object and no prose. Required fields:
                role: LUNA | TERRA | SOL (must equal the requested role)
                outcome: ACCEPT | REJECT | DEFER
                relationType: CAUSES | CONTRIBUTES_TO for ACCEPT; null otherwise
                evidenceLevel: SUPPORTED | REPORTED for ACCEPT; HYPOTHESIZED otherwise
                confidence: number from 0 to 1
                reasonCodes: non-empty array of strings
                evidenceIds: array containing only supplied evidence IDs
                rationale: non-empty string
                structuredAssessment: an object with every field below:
                  sourceGrounding: SUPPORTED | CONTRADICTED | UNKNOWN
                  targetGrounding: SUPPORTED | CONTRADICTED | UNKNOWN
                  temporalOrder: SUPPORTED | CONTRADICTED | UNKNOWN
                  concreteMechanism: SUPPORTED | CONTRADICTED | UNKNOWN
                  carrierContinuity: SUPPORTED | CONTRADICTED | UNKNOWN
                  contradiction: PRESENT | ABSENT | UNKNOWN
                  materialAlternative: PRESENT | ABSENT | UNKNOWN
                  contradictionEvidenceIds: array of supplied evidence IDs; non-empty only for PRESENT
                  materialAlternativeEvidenceIds: array of supplied evidence IDs; non-empty only for PRESENT
                ACCEPT must cite at least one source-event evidence ID and one target-event evidence ID.
                ACCEPT requires both grounding fields, temporalOrder, concreteMechanism, and carrierContinuity to be
                SUPPORTED, and contradiction and materialAlternative to be ABSENT.
                REJECT requires at least one causal dimension to be CONTRADICTED or contradiction to be PRESENT.
                DEFER requires a specific UNKNOWN material dimension or an evidenced PRESENT materialAlternative.
                Every structured evidence ID must also occur in evidenceIds.
                Cite relationEvidence or articleContexts too when their quote, mechanism, or excerpt is used.
                Never return null for any required field.
                """;
        private static final String EVIDENCE_REPAIR_SYSTEM = """
                CHAINNEWS_FINAL_PATH_EVIDENCE_REPAIR_V1
                You correct evidence identifiers in one already completed causal-leg decision.
                Do not reconsider, restate, or change the role, outcome, relation type, evidence level, confidence,
                reason codes, rationale, or structured assessment. For every invalid identifier, including one used
                by the structured assessment, select the intended exact identifier only from the supplied
                sourceEvidence, targetEvidence, relationEvidence, or articleContexts catalogs. Do not add or remove
                citations.

                Return one JSON object and no prose, with exactly these fields:
                originalCallId: the supplied original decision call ID
                replacements: an array with exactly one object per invalid ID
                Each replacement object has exactly two fields: invalid and corrected.
                corrected must be an exact evidence ID from the supplied catalogs.
                Never return semantic decision fields and never return null.
                """;

        private final ChatModel chat;
        private final ObjectMapper json;
        private final Map<Role, String> models;
        private final Duration timeout;

        SpringAiRoleReviewer(ChatModel chat, ObjectMapper json, Map<Role, String> models, Duration timeout) {
            this.chat = Objects.requireNonNull(chat);
            this.json = Objects.requireNonNull(json);
            this.models = Map.copyOf(models);
            this.timeout = Objects.requireNonNull(timeout);
            if (timeout.isZero()
                    || timeout.isNegative()
                    || !this.models.keySet().containsAll(Set.of(Role.LUNA, Role.TERRA, Role.SOL))) {
                throw new IllegalArgumentException("invalid final-path role reviewer configuration");
            }
        }

        @Override
        public ModelResponse review(Role role, Dossier dossier, List<Decision> priorDecisions) {
            var request = new LinkedHashMap<String, Object>();
            request.put("contract", CONTRACT);
            request.put("role", role.name());
            request.put("dossier", dossier.report());
            if (role == Role.SOL) {
                request.put(
                        "priorDecisions",
                        priorDecisions.stream().map(Decision::report).toList());
                request.put("disagreementMatrix", disagreementMatrix(priorDecisions));
            }
            return call(SYSTEM, request, models.get(role));
        }

        @Override
        public ModelResponse repairEvidence(
                Role role,
                Dossier dossier,
                Decision originalDecision,
                List<String> invalidEvidenceIds,
                String originalModel) {
            var request = new LinkedHashMap<String, Object>();
            request.put("contract", "final-path-evidence-repair-v1");
            request.put("role", role.name());
            request.put("originalCallId", originalDecision.callId());
            request.put("originalDecision", originalDecision.report());
            request.put("invalidEvidenceIds", invalidEvidenceIds);
            request.put(
                    "sourceEvidence",
                    dossier.source().evidence().stream().map(Evidence::report).toList());
            request.put(
                    "targetEvidence",
                    dossier.target().evidence().stream().map(Evidence::report).toList());
            request.put(
                    "relationEvidence",
                    dossier.relationEvidence().stream()
                            .map(RelationEvidence::report)
                            .toList());
            request.put(
                    "articleContexts",
                    dossier.articleContexts().stream()
                            .map(ArticleContext::report)
                            .toList());
            return call(EVIDENCE_REPAIR_SYSTEM, request, originalModel);
        }

        private ModelResponse call(String system, Map<String, Object> request, String model) {
            var options =
                    chat.getOptions().mutate().model(model).temperature(0.0).build();
            var prompt = new Prompt(
                    List.of(new SystemMessage(system), new UserMessage(json.writeValueAsString(request))), options);
            var response = bounded(() -> chat.call(prompt));
            if (response == null
                    || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                throw new ReviewHalted("FINAL_PATH_PROVIDER_OUTCOME_UNKNOWN");
            }
            var usage = response.getMetadata() == null
                    ? null
                    : response.getMetadata().getUsage();
            return new ModelResponse(
                    UUID.randomUUID().toString(),
                    "openrouter",
                    model,
                    response.getResult().getOutput().getText(),
                    usage == null ? null : number(usage.getPromptTokens()),
                    usage == null ? null : number(usage.getCompletionTokens()),
                    usage == null ? null : number(usage.getCacheReadInputTokens()));
        }

        private ChatResponse bounded(Callable<ChatResponse> call) {
            var future = new FutureTask<>(call);
            var worker = Thread.ofVirtual().name("benchmark-final-path-review").start(future);
            try {
                return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException timeoutFailure) {
                future.cancel(true);
                worker.interrupt();
                throw new ReviewHalted("FINAL_PATH_PROVIDER_TIMEOUT", timeoutFailure);
            } catch (InterruptedException interrupted) {
                future.cancel(true);
                worker.interrupt();
                Thread.currentThread().interrupt();
                throw new ReviewHalted("FINAL_PATH_PROVIDER_INTERRUPTED", interrupted);
            } catch (ExecutionException failed) {
                var cause = failed.getCause();
                if (cause instanceof RuntimeException runtime) throw runtime;
                throw new ReviewHalted("FINAL_PATH_PROVIDER_FAILURE", cause);
            }
        }

        private static Long number(Number value) {
            return value == null ? null : value.longValue();
        }
    }

    static final class FileJournal implements Journal {
        private final Path file;
        private final ObjectMapper json;

        FileJournal(Path file, ObjectMapper json) {
            this.file = Objects.requireNonNull(file).toAbsolutePath();
            this.json = Objects.requireNonNull(json);
        }

        @Override
        public synchronized void save(Map<String, Object> report) {
            var temporary = file.resolveSibling(file.getFileName() + ".tmp");
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(temporary, json.writeValueAsString(report));
                try {
                    Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException failure) {
                throw new ReviewHalted("FINAL_PATH_JOURNAL_WRITE_FAILED", failure);
            }
        }

        @Override
        public synchronized Map<String, Object> load() {
            if (!Files.exists(file)) return Map.of();
            try {
                @SuppressWarnings("unchecked")
                var result = (Map<String, Object>) json.readValue(Files.readString(file), Map.class);
                // Checkpoints intentionally contain nulls (for example stopReason, finalDecision and pendingRole).
                // Map.copyOf rejects them and made a valid paid checkpoint impossible to resume.
                return Collections.unmodifiableMap(new LinkedHashMap<>(result));
            } catch (IOException | RuntimeException failure) {
                throw new ReviewHalted("FINAL_PATH_CHECKPOINT_READ_FAILED", failure);
            }
        }
    }

    static final class ReviewHalted extends RuntimeException {
        private final String reason;

        ReviewHalted(String reason) {
            super(reason);
            this.reason = reason;
        }

        ReviewHalted(String reason, Throwable cause) {
            super(reason, cause);
            this.reason = reason;
        }

        String reason() {
            return reason;
        }
    }

    private static class ReviewContractFailure extends RuntimeException {
        ReviewContractFailure(String message) {
            super(message);
        }

        ReviewContractFailure(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final class EvidenceCitationFailure extends ReviewContractFailure {
        private final Decision originalDecision;
        private final List<String> invalidEvidenceIds;

        EvidenceCitationFailure(String message, Decision originalDecision, List<String> invalidEvidenceIds) {
            super(message);
            this.originalDecision = Objects.requireNonNull(originalDecision);
            this.invalidEvidenceIds = List.copyOf(invalidEvidenceIds);
        }

        Decision originalDecision() {
            return originalDecision;
        }

        List<String> invalidEvidenceIds() {
            return invalidEvidenceIds;
        }
    }
}
