package dev.vlfors.chainnews.validation.internal.application.verification;

import dev.vlfors.chainnews.validation.internal.application.port.AssessmentDetail;
import dev.vlfors.chainnews.validation.internal.domain.CheckResult;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions.AssertionMode;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions.Position;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions.Role;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions.Strength;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions.TargetKind;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.RelationEvidenceRef;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.ResolutionStatus;
import dev.vlfors.chainnews.validation.internal.domain.TemporalOutcome;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport.AlternativePlausibility;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport.StepSupport;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Builds the immutable verification report of one untrusted assessment detail: contract
 * admissibility, exact evidence resolution, independent temporal verification, mechanism topology
 * and grounding, counter evidence and alternatives, and internal consistency. It never invents
 * evidence or mechanism nodes and never drops an unresolved reference.
 */
public final class AssessmentVerifier {
    /** Includes {@code temporal-verification-v1}, the independent repeat of {@code causal-temporal-v1}. */
    public static final String VERSION = "causal-verification-v6-mechanism-discovery";

    public static final int MAX_MECHANISM_STEPS = 6;

    static final Set<String> CONCLUSIONS = Set.of("SUPPORTED", "NOT_SUPPORTED", "UNDETERMINED", "CONTESTED");
    static final Set<String> QUALITY = Set.of("PASSED", "DEGRADED", "DETERMINISTIC");
    static final Set<String> REASON_CODES = Set.of(
            "TEMPORAL_INCOMPATIBLE",
            "IMPLAUSIBLE",
            "INSUFFICIENT_EVIDENCE",
            "MISSING_GROUNDED_CONTEXT",
            "EVIDENCE_CONFLICT",
            "MECHANISM_GROUNDED",
            "UNRESOLVED_CLASSIFICATION",
            "NO_PAIR_SPECIFIC_SIGNAL",
            "UNRESOLVED_ENDPOINT",
            "SELF_PAIR");
    static final Set<String> BLOCKING_UNCERTAINTY =
            Set.of("CONFOUNDER_POSSIBLE", "ENTITY_AMBIGUOUS", "EVIDENCE_CONFLICT", "MECHANISM_SPECULATIVE");
    static final Set<String> NON_BLOCKING_UNCERTAINTY =
            Set.of("NO_COUNTER_EVIDENCE_PROVIDED", "COARSE_TIME", "SINGLE_PUBLISHER", "UNRESOLVED_CLASSIFICATION");

    private final TemporalVerifier temporalVerifier = new TemporalVerifier();

    public VerificationReport verify(RelationHypothesis hypothesis, AssessmentDetail detail) {
        if (detail.contractVersion() != 2) return unsupported(hypothesis, detail);
        var unsupported = new ArrayList<String>();
        var conclusion = known(detail.assessmentConclusion(), CONCLUSIONS, unsupported);
        var quality = known(detail.qualityStatus(), QUALITY, unsupported);
        var type = detail.recommendedRelationType() == null
                ? null
                : parse(RelationType.class, detail.recommendedRelationType(), unsupported);
        if (!"INFLUENCE".equals(detail.relationFamily())) unsupported.add("relationFamily");
        var links = new ArrayList<ParsedLink>();
        for (var link : detail.evidenceLinks()) {
            var parsed = new ParsedLink(
                    link.evidenceId(),
                    parse(Role.class, link.evidenceRole(), unsupported),
                    parse(Position.class, link.position(), unsupported),
                    parse(TargetKind.class, link.targetKind(), unsupported),
                    link.targetRef(),
                    parse(AssertionMode.class, link.assertionMode(), unsupported),
                    parse(Strength.class, link.strength(), unsupported));
            links.add(parsed);
        }
        var steps = detail.mechanismChain().stream()
                .map(step -> parse(StepSupport.class, step.support(), unsupported))
                .toList();
        var alternatives = detail.alternativeCauses().stream()
                .map(it -> parse(AlternativePlausibility.class, it.relativePlausibility(), unsupported))
                .toList();
        var source = operand(detail.source(), unsupported);
        var target = operand(detail.target(), unsupported);
        var temporal = detail.temporal();
        var upstreamRelation =
                temporal == null ? null : parse(TemporalVerifier.Relation.class, temporal.relation(), unsupported);
        var upstreamPlausibility = temporal == null
                ? null
                : parse(TemporalVerifier.Plausibility.class, temporal.plausibility(), unsupported);
        if (temporal == null) unsupported.add("temporal");
        if (!unsupported.isEmpty() || links.stream().anyMatch(ParsedLink::incomplete)) {
            return unsupported(hypothesis, detail);
        }

        var temporalOutcome = temporalVerifier.verify(
                source,
                target,
                upstreamRelation,
                upstreamPlausibility,
                temporal.gapSeconds(),
                temporal.reasonCodes(),
                temporal.policyVersion());
        var refs = resolve(hypothesis, detail, links);
        var evidence = evidenceCheck(detail, refs);
        var mechanism = mechanismCheck(detail, refs, steps, conclusion);
        var alternativeCheck = alternativeCheck(refs, alternatives);
        var upstreamCodes = new ArrayList<String>();
        var unknownCodes = new ArrayList<String>();
        detail.reasonCodes().forEach(code -> (REASON_CODES.contains(code) ? upstreamCodes : unknownCodes).add(code));
        var blocking = new ArrayList<String>();
        if (unresolvedClassification(detail.source()) || unresolvedClassification(detail.target())) {
            upstreamCodes.add("UNRESOLVED_CLASSIFICATION");
        }
        detail.uncertaintyCodes().forEach(code -> {
            if (BLOCKING_UNCERTAINTY.contains(code)) blocking.add(code);
            else if (!NON_BLOCKING_UNCERTAINTY.contains(code)) unknownCodes.add(code);
        });
        var identityViolated = !hypothesis.hypothesisId().equals(detail.hypothesisId())
                || !hypothesis.identity().sourceEventId().equals(detail.sourceEventId())
                || !hypothesis.identity().targetEventId().equals(detail.targetEventId())
                || detail.sourceEventId().equals(detail.targetEventId());
        var consistency = consistencyCheck(detail, identityViolated, unknownCodes, blocking, conclusion, type);
        var facts = new VerificationReport.Facts(
                true,
                identityViolated,
                conclusion,
                type,
                upstreamCodes,
                unknownCodes,
                blocking,
                quality,
                steps,
                alternatives,
                explicitClaimOrder(detail, refs));
        return new VerificationReport(
                hypothesis.hypothesisId(),
                detail.analysisId(),
                VERSION,
                temporalOutcome,
                temporalCheck(temporalOutcome, lateSourceForAggregateTarget(source, target)),
                evidence,
                mechanism,
                alternativeCheck,
                consistency,
                refs,
                facts);
    }

    /** REL-55: shortest target interval treated as an aggregate over a period. */
    static final Duration AGGREGATE_TARGET_MIN = Duration.ofDays(3);

    /**
     * REL-55: the target is an OCCURRED movement over at least {@link #AGGREGATE_TARGET_MIN} and the source starts
     * in its second half — most of the target happened before the source.
     */
    static boolean lateSourceForAggregateTarget(TemporalVerifier.Operand source, TemporalVerifier.Operand target) {
        if (source.start() == null
                || target.start() == null
                || target.endExclusive() == null
                || target.lifecycle() != TemporalVerifier.Lifecycle.OCCURRED) {
            return false;
        }
        var duration = Duration.between(target.start(), target.endExclusive());
        if (duration.compareTo(AGGREGATE_TARGET_MIN) < 0) return false;
        return !source.start().isBefore(target.start().plus(duration.dividedBy(2)));
    }

    private VerificationReport unsupported(RelationHypothesis hypothesis, AssessmentDetail detail) {
        var none = CheckResult.of(List.of(), List.of(), List.of());
        return new VerificationReport(
                hypothesis.hypothesisId(),
                detail.analysisId(),
                VERSION,
                TemporalOutcome.TEMPORAL_INDETERMINATE,
                CheckResult.of(List.of(), List.of(ReasonCode.TEMPORAL_INDETERMINATE), List.of()),
                none,
                none,
                none,
                CheckResult.of(List.of(ReasonCode.ASSESSMENT_CONTRACT_UNSUPPORTED), List.of(), List.of()),
                List.of(),
                VerificationReport.Facts.unsupported());
    }

    private static boolean unresolvedClassification(AssessmentDetail.EventSnapshot snapshot) {
        return snapshot != null
                && snapshot.eventType() != null
                && (snapshot.eventType().startsWith("UNCLASSIFIED:")
                        || snapshot.eventType().startsWith("UNMAPPED:")
                        || snapshot.eventType().startsWith("DISPUTED:"));
    }

    private static CheckResult temporalCheck(TemporalOutcome outcome, boolean lateSource) {
        var check = temporalCheck(outcome);
        if (!lateSource) return check;
        var warnings = new ArrayList<ReasonCode>(check.reasonCodes());
        warnings.add(ReasonCode.LATE_SOURCE_FOR_AGGREGATE_TARGET);
        return check.verdict() == CheckResult.Verdict.FAIL
                ? CheckResult.of(check.reasonCodes(), List.of(ReasonCode.LATE_SOURCE_FOR_AGGREGATE_TARGET), List.of())
                : CheckResult.of(List.of(), warnings, List.of());
    }

    private static CheckResult temporalCheck(TemporalOutcome outcome) {
        return switch (outcome) {
            case TEMPORAL_CONFIRMED -> CheckResult.of(List.of(), List.of(), List.of(outcome.code()));
            case TEMPORAL_INDETERMINATE -> CheckResult.of(List.of(), List.of(outcome.code()), List.of());
            case TEMPORAL_INCOMPATIBLE, TEMPORAL_ASSESSMENT_MISMATCH ->
                CheckResult.of(List.of(outcome.code()), List.of(), List.of());
        };
    }

    /** Exact resolution of every typed link; duplicates collapse on the directed reference key. */
    private static List<RelationEvidenceRef> resolve(
            RelationHypothesis hypothesis, AssessmentDetail detail, List<ParsedLink> links) {
        var catalog = new HashMap<String, AssessmentDetail.CatalogEvidence>();
        detail.evidenceCatalog().forEach(item -> catalog.putIfAbsent(item.evidenceId(), item));
        var stepRefs = detail.mechanismChain().stream()
                .map(step -> stepRef(step.sequence()))
                .collect(Collectors.toSet());
        var refs = new LinkedHashMap<String, RelationEvidenceRef>();
        for (var link : links) {
            var item = catalog.get(link.evidenceId());
            var status = status(detail, link, item, stepRefs);
            var ref = new RelationEvidenceRef(
                    hypothesis.hypothesisId(),
                    detail.analysisId(),
                    link.evidenceId(),
                    item == null ? null : item.eventId(),
                    item == null ? null : item.articleId(),
                    item == null ? null : item.mentionId(),
                    item == null ? null : item.publisherKey(),
                    item == null ? null : item.provenanceFingerprint(),
                    link.role(),
                    link.position(),
                    link.targetKind(),
                    link.targetRef(),
                    link.assertionMode(),
                    link.strength(),
                    status);
            refs.putIfAbsent(ref.key(), ref);
        }
        return List.copyOf(refs.values());
    }

    private static ResolutionStatus status(
            AssessmentDetail detail, ParsedLink link, AssessmentDetail.CatalogEvidence item, Set<String> stepRefs) {
        if (item == null) return ResolutionStatus.MISSING;
        var snapshot = item.eventId().equals(detail.sourceEventId())
                ? detail.source()
                : item.eventId().equals(detail.targetEventId()) ? detail.target() : null;
        var mediatedStepEvidence = snapshot == null
                && link.targetKind() == TargetKind.MECHANISM_STEP
                && (!item.relationClaim() || stepRefs.contains(link.targetRef()));
        if (snapshot == null && !mediatedStepEvidence) return ResolutionStatus.TARGET_MISMATCH;
        if (!link.evidenceId().equals(item.provenanceFingerprint())
                || snapshot != null && item.membershipVersion() != snapshot.membershipVersion()
                || snapshot == null && item.membershipVersion() <= 0) {
            return ResolutionStatus.FINGERPRINT_MISMATCH;
        }
        var targetValid = switch (link.targetKind()) {
            case RELATION -> EvidenceDimensions.RELATION_REF.equals(link.targetRef());
            case MECHANISM_STEP -> stepRefs.contains(link.targetRef());
            case EVENT ->
                !item.relationClaim()
                        && ((EvidenceDimensions.SOURCE_REF.equals(link.targetRef())
                                        && item.eventId().equals(detail.sourceEventId()))
                                || (EvidenceDimensions.TARGET_REF.equals(link.targetRef())
                                        && item.eventId().equals(detail.targetEventId())));
        };
        // An article relation claim supports only the hypothesis it states, exactly source -> target; a
        // claim of the reverse direction may still weaken or contextualise it.
        if (item.relationClaim() && !mediatedStepEvidence) {
            var forward = detail.sourceEventId().equals(item.causeEventId())
                    && detail.targetEventId().equals(item.effectEventId());
            var reverse = detail.sourceEventId().equals(item.effectEventId())
                    && detail.targetEventId().equals(item.causeEventId());
            if (item.claimId() == null
                    || !(forward || reverse && !link.position().equals(EvidenceDimensions.Position.SUPPORTS))) {
                targetValid = false;
            }
        }
        if (!targetValid) return ResolutionStatus.TARGET_MISMATCH;
        return item.baseline() || snapshot != null && snapshot.evidenceBaseline()
                ? ResolutionStatus.RESOLVED_BASELINE
                : ResolutionStatus.RESOLVED_EXACT;
    }

    /**
     * Whether a cited, exactly resolved, relation-level supporting link is a stored EXPLICIT, unhedged
     * article claim of exactly {@code source -> target}. Such a claim states the order of the events itself.
     */
    static boolean explicitClaimOrder(AssessmentDetail detail, List<RelationEvidenceRef> refs) {
        var catalog = new HashMap<String, AssessmentDetail.CatalogEvidence>();
        detail.evidenceCatalog().forEach(item -> catalog.putIfAbsent(item.evidenceId(), item));
        return refs.stream()
                .filter(RelationEvidenceRef::explicitRelationClaim)
                .map(ref -> catalog.get(ref.evidenceId()))
                .anyMatch(item -> item != null
                        && item.explicitUnhedgedClaim()
                        && detail.sourceEventId().equals(item.causeEventId())
                        && detail.targetEventId().equals(item.effectEventId()));
    }

    private static CheckResult evidenceCheck(AssessmentDetail detail, List<RelationEvidenceRef> refs) {
        var failures = new ArrayList<ReasonCode>();
        var warnings = new ArrayList<ReasonCode>();
        for (var ref : refs) {
            switch (ref.resolutionStatus()) {
                case MISSING -> failures.add(ReasonCode.EVIDENCE_MISSING);
                case FINGERPRINT_MISMATCH -> failures.add(ReasonCode.EVIDENCE_FINGERPRINT_MISMATCH);
                case TARGET_MISMATCH -> failures.add(ReasonCode.EVIDENCE_TARGET_MISMATCH);
                case RESOLVED_BASELINE -> warnings.add(ReasonCode.EVIDENCE_BASELINE_NOT_STRICT);
                case RESOLVED_EXACT -> {}
            }
        }
        var catalog = detail.evidenceCatalog().stream()
                .map(AssessmentDetail.CatalogEvidence::evidenceId)
                .collect(Collectors.toSet());
        var cited = new ArrayList<String>();
        detail.mechanismChain().forEach(step -> cited.addAll(step.evidenceIds()));
        detail.alternativeCauses().forEach(alternative -> cited.addAll(alternative.evidenceIds()));
        if (!catalog.containsAll(cited)) failures.add(ReasonCode.EVIDENCE_MISSING);
        return CheckResult.of(failures, warnings, List.of());
    }

    private static CheckResult mechanismCheck(
            AssessmentDetail detail, List<RelationEvidenceRef> refs, List<StepSupport> supports, String conclusion) {
        var chain = detail.mechanismChain();
        var failures = new ArrayList<ReasonCode>();
        var warnings = new ArrayList<ReasonCode>();
        if (chain.isEmpty()) {
            ("SUPPORTED".equals(conclusion) ? failures : warnings).add(ReasonCode.MECHANISM_EMPTY);
            return CheckResult.of(failures, warnings, List.of());
        }
        if (chain.size() > MAX_MECHANISM_STEPS) failures.add(ReasonCode.MECHANISM_BROKEN);
        var nodes = new HashSet<String>();
        for (int index = 0; index < chain.size(); index++) {
            var step = chain.get(index);
            if (step.sequence() != index + 1) failures.add(ReasonCode.MECHANISM_BROKEN);
            if (index == 0 && !EvidenceDimensions.SOURCE_REF.equals(step.causeRef()))
                failures.add(ReasonCode.MECHANISM_BROKEN);
            if (index == chain.size() - 1 && !EvidenceDimensions.TARGET_REF.equals(step.effectRef())) {
                failures.add(ReasonCode.MECHANISM_BROKEN);
            }
            if (index > 0 && !Objects.equals(chain.get(index - 1).effectRef(), step.causeRef())) {
                failures.add(ReasonCode.MECHANISM_BROKEN);
            }
            if (Objects.equals(step.causeRef(), step.effectRef())) failures.add(ReasonCode.MECHANISM_CYCLE);
            if (index < chain.size() - 1) {
                var node = step.effectRef();
                if (EvidenceDimensions.SOURCE_REF.equals(node)
                        || EvidenceDimensions.TARGET_REF.equals(node)
                        || !nodes.add(node)) {
                    failures.add(ReasonCode.MECHANISM_CYCLE);
                }
            }
            var stepRef = stepRef(step.sequence());
            var bound = refs.stream()
                    .filter(ref -> ref.targetKind() == TargetKind.MECHANISM_STEP
                            && ref.targetRef().equals(stepRef))
                    .toList();
            // Typed links are authoritative; the denormalized id list must equal them exactly.
            var linkIds = bound.stream().map(RelationEvidenceRef::evidenceId).collect(Collectors.toSet());
            if (!Set.copyOf(step.evidenceIds()).equals(linkIds) || !stepRef.equals(step.stepRef())) {
                failures.add(ReasonCode.MECHANISM_EVIDENCE_MISMATCH);
            }
            var support = supports.get(index);
            var resolved = bound.stream().filter(RelationEvidenceRef::resolved).toList();
            if (support != StepSupport.HYPOTHETICAL && resolved.isEmpty()) {
                failures.add(ReasonCode.MECHANISM_NOT_FULLY_GROUNDED);
            }
            if (support == StepSupport.SUPPORTED
                    && resolved.stream()
                            .noneMatch(ref -> ref.supports() && ref.strength().material())) {
                failures.add(ReasonCode.MECHANISM_NOT_FULLY_GROUNDED);
            }
            // In the linear MVP chain every step is critical.
            if (support == StepSupport.HYPOTHETICAL || support == StepSupport.PARTIALLY_SUPPORTED) {
                warnings.add(ReasonCode.MECHANISM_NOT_FULLY_GROUNDED);
            }
            if (support == StepSupport.CONTESTED) warnings.add(ReasonCode.CONTESTED);
        }
        return CheckResult.of(failures, warnings, List.of());
    }

    private static CheckResult alternativeCheck(
            List<RelationEvidenceRef> refs, List<AlternativePlausibility> alternatives) {
        var warnings = new ArrayList<ReasonCode>();
        var notes = new ArrayList<ReasonCode>();
        var counter = refs.stream().filter(RelationEvidenceRef::counter).toList();
        if (counter.isEmpty()) notes.add(ReasonCode.COUNTER_EVIDENCE_NOT_FOUND);
        if (counter.stream().anyMatch(ref -> ref.resolved() && ref.strength().material())) {
            warnings.add(ReasonCode.COUNTER_EVIDENCE_MATERIAL);
        }
        for (var alternative : alternatives) {
            if (alternative.material()) warnings.add(ReasonCode.ALTERNATIVE_CAUSE_MATERIAL);
            else if (alternative == AlternativePlausibility.UNKNOWN) warnings.add(ReasonCode.ALTERNATIVE_CAUSE_UNKNOWN);
            else notes.add(ReasonCode.ALTERNATIVE_CAUSE_LOWER);
        }
        return CheckResult.of(List.of(), warnings, notes);
    }

    private static CheckResult consistencyCheck(
            AssessmentDetail detail,
            boolean identityViolated,
            List<String> unknownCodes,
            List<String> blocking,
            String conclusion,
            RelationType type) {
        var failures = new ArrayList<ReasonCode>();
        var warnings = new ArrayList<ReasonCode>();
        if (identityViolated) failures.add(ReasonCode.IDENTITY_VIOLATION);
        var events = Set.of(detail.sourceEventId(), detail.targetEventId());
        if (!detail.source().eventId().equals(detail.sourceEventId())
                || !detail.target().eventId().equals(detail.targetEventId())
                || ("SUPPORTED".equals(conclusion) && type == null)
                || ("NOT_SUPPORTED".equals(conclusion) && type != null)) {
            failures.add(ReasonCode.ANALYSIS_DETAIL_MISMATCH);
        }
        if (citesForeignEvidence(detail, events)) {
            warnings.add(ReasonCode.FOREIGN_EVIDENCE_ROLE_MISMATCH);
        }
        if (!unknownCodes.isEmpty()) warnings.add(ReasonCode.UNKNOWN_UPSTREAM_CODE);
        if (!blocking.isEmpty()) warnings.add(ReasonCode.BLOCKING_UNCERTAINTY);
        return CheckResult.of(failures, warnings, List.of());
    }

    /**
     * Group context may contain unrelated Events. A cited foreign Event is valid only as evidence of an explicit
     * mechanism step; it can never masquerade as relation-level, alternative-cause, source or target evidence.
     */
    private static boolean citesForeignEvidence(AssessmentDetail detail, Set<UUID> pairEvents) {
        var mediated = new HashSet<String>();
        detail.mechanismChain().forEach(step -> mediated.addAll(step.evidenceIds()));
        detail.evidenceLinks().stream()
                .filter(link -> "MECHANISM_STEP".equals(link.targetKind()))
                .forEach(link -> mediated.add(link.evidenceId()));
        var disallowed = new HashSet<String>();
        detail.evidenceLinks().stream()
                .filter(link -> !"MECHANISM_STEP".equals(link.targetKind()))
                .forEach(link -> disallowed.add(link.evidenceId()));
        detail.alternativeCauses().forEach(alternative -> disallowed.addAll(alternative.evidenceIds()));
        var cited = new HashSet<>(mediated);
        cited.addAll(disallowed);
        return detail.evidenceCatalog().stream()
                .anyMatch(item -> !pairEvents.contains(item.eventId())
                        && cited.contains(item.evidenceId())
                        && (disallowed.contains(item.evidenceId()) || !mediated.contains(item.evidenceId())));
    }

    private static TemporalVerifier.Operand operand(AssessmentDetail.EventSnapshot snapshot, List<String> unsupported) {
        if (snapshot == null) {
            unsupported.add("snapshot");
            return null;
        }
        var granularity = parse(TemporalVerifier.Granularity.class, snapshot.granularity(), unsupported);
        var lifecycle = parse(TemporalVerifier.Lifecycle.class, snapshot.lifecycle(), unsupported);
        if (granularity == null || lifecycle == null) return null;
        return new TemporalVerifier.Operand(snapshot.start(), snapshot.endExclusive(), granularity, lifecycle);
    }

    static String stepRef(int sequence) {
        return "s" + sequence;
    }

    private static String known(String value, Set<String> allowed, List<String> unsupported) {
        if (value == null || !allowed.contains(value)) {
            unsupported.add(String.valueOf(value));
            return null;
        }
        return value;
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value, List<String> unsupported) {
        if (value != null) {
            for (var constant : type.getEnumConstants()) {
                if (constant.name().equals(value)) return constant;
            }
        }
        unsupported.add(type.getSimpleName());
        return null;
    }

    private record ParsedLink(
            String evidenceId,
            Role role,
            Position position,
            TargetKind targetKind,
            String targetRef,
            AssertionMode assertionMode,
            Strength strength) {
        boolean incomplete() {
            return evidenceId == null
                    || role == null
                    || position == null
                    || targetKind == null
                    || targetRef == null
                    || assertionMode == null
                    || strength == null;
        }
    }

    /** Distinct publisher keys of resolved supporting evidence: a diversity proxy, not independence. */
    public static Map<String, Long> supportingPublishers(List<RelationEvidenceRef> refs) {
        return refs.stream()
                .filter(ref -> ref.resolved() && ref.supports() && ref.publisherKey() != null)
                .collect(Collectors.groupingBy(RelationEvidenceRef::publisherKey, Collectors.counting()));
    }
}
