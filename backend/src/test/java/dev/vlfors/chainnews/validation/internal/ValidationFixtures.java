package dev.vlfors.chainnews.validation.internal;

import dev.vlfors.chainnews.validation.internal.application.port.AssessmentDetail;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisStatus;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Builders for validation tests. The default detail is the strict accept case: a supported
 * {@code CONTRIBUTES_TO} with one exact explicit relation claim and a fully supported one-step chain.
 */
public final class ValidationFixtures {
    public static final UUID SOURCE = new UUID(0, 1);
    public static final UUID TARGET = new UUID(0, 2);
    public static final Instant NOW = Instant.parse("2026-11-03T10:00:00Z");
    public static final String SOURCE_EVIDENCE = ValidationFingerprint.sha256("evidence|source");
    public static final String TARGET_EVIDENCE = ValidationFingerprint.sha256("evidence|target");

    private ValidationFixtures() {}

    public static RelationHypothesis hypothesis() {
        var identity = HypothesisIdentity.influence(SOURCE, TARGET);
        return new RelationHypothesis(
                identity.hypothesisId(), identity, HypothesisStatus.ACTIVE, 1, null, 0, 0, NOW, NOW);
    }

    public static Detail detail() {
        return new Detail();
    }

    public static AssessmentDetail.Link link(
            String evidenceId,
            String role,
            String position,
            String targetKind,
            String targetRef,
            String mode,
            String strength) {
        return new AssessmentDetail.Link(evidenceId, role, position, targetKind, targetRef, mode, strength);
    }

    public static AssessmentDetail.Link relationClaim(String evidenceId) {
        return link(evidenceId, "EXPLICIT_CAUSAL_CLAIM", "SUPPORTS", "RELATION", "RELATION", "EXPLICIT", "MODERATE");
    }

    public static AssessmentDetail.Link stepLink(String evidenceId, int sequence, String strength) {
        return link(
                evidenceId, "MECHANISM_STATEMENT", "SUPPORTS", "MECHANISM_STEP", "s" + sequence, "EXPLICIT", strength);
    }

    public static AssessmentDetail.Step step(
            int sequence, String cause, String effect, String support, String... evidenceIds) {
        return new AssessmentDetail.Step(
                sequence, "s" + sequence, cause, effect, "change " + sequence, List.of(evidenceIds), support);
    }

    public static AssessmentDetail.CatalogEvidence catalog(UUID eventId, String evidenceId, String publisher) {
        return new AssessmentDetail.CatalogEvidence(
                eventId,
                evidenceId,
                UUID.nameUUIDFromBytes(("m" + evidenceId).getBytes()),
                UUID.nameUUIDFromBytes(("a" + evidenceId).getBytes()),
                publisher,
                evidenceId,
                1,
                false,
                NOW,
                "Statement " + evidenceId.substring(0, 6));
    }

    /** A stored article relation claim of {@code cause -> effect}, cited from the cause event's catalog. */
    public static AssessmentDetail.CatalogEvidence claimCatalog(
            String evidenceId, UUID cause, UUID effect, String claimKind, Boolean hedged) {
        return new AssessmentDetail.CatalogEvidence(
                cause,
                evidenceId,
                UUID.nameUUIDFromBytes(("m" + evidenceId).getBytes()),
                UUID.nameUUIDFromBytes(("a" + evidenceId).getBytes()),
                "ap",
                evidenceId,
                1,
                false,
                NOW,
                "Claim " + evidenceId.substring(0, 6),
                AssessmentDetail.CatalogEvidence.RELATION_CLAIM,
                UUID.nameUUIDFromBytes(("c" + evidenceId).getBytes()),
                cause,
                effect,
                claimKind,
                hedged);
    }

    /** Mutable builder of an assessment detail; every field starts at the strict accept case. */
    public static final class Detail {
        public int contractVersion = 2;
        public UUID analysisId = UUID.nameUUIDFromBytes("analysis".getBytes());
        public UUID hypothesisId = hypothesis().hypothesisId();
        public String relationFamily = "INFLUENCE";
        public UUID candidateId = new UUID(1, 1);
        public long generation = 1;
        public UUID sourceEventId = SOURCE;
        public UUID targetEventId = TARGET;
        public Instant sourceStart = Instant.parse("2026-01-10T00:00:00Z");
        public Instant sourceEnd = Instant.parse("2026-01-11T00:00:00Z");
        public Instant targetStart = Instant.parse("2026-02-10T00:00:00Z");
        public Instant targetEnd = Instant.parse("2026-02-11T00:00:00Z");
        public String sourceGranularity = "DAY";
        public String targetGranularity = "DAY";
        public String sourceLifecycle = "OCCURRED";
        public String targetLifecycle = "OCCURRED";
        public String sourceEventType = "STRIKE";
        public String targetEventType = "PRICE_CHANGE";
        public boolean sourceBaseline = false;
        public String temporalRelation = "BEFORE";
        public String temporalPlausibility = "COMPATIBLE";
        public Long temporalGapSeconds = 2_592_000L;
        public List<String> temporalReasonCodes = List.of("SOURCE_ENDS_BEFORE_TARGET");
        public String temporalPolicy = "causal-temporal-v1";
        public String recommendedType = "CONTRIBUTES_TO";
        public String conclusion = "SUPPORTED";
        public List<String> reasonCodes = new ArrayList<>(List.of("MECHANISM_GROUNDED"));
        public List<AssessmentDetail.Step> steps =
                new ArrayList<>(List.of(step(1, "SOURCE", "TARGET", "SUPPORTED", SOURCE_EVIDENCE)));
        public List<AssessmentDetail.Link> links =
                new ArrayList<>(List.of(relationClaim(SOURCE_EVIDENCE), stepLink(SOURCE_EVIDENCE, 1, "MODERATE")));
        public List<AssessmentDetail.Alternative> alternatives = new ArrayList<>();
        public List<String> uncertaintyCodes = new ArrayList<>(List.of("NO_COUNTER_EVIDENCE_PROVIDED"));
        public List<AssessmentDetail.CatalogEvidence> catalog = new ArrayList<>(
                List.of(catalog(SOURCE, SOURCE_EVIDENCE, "ap"), catalog(TARGET, TARGET_EVIDENCE, "reuters")));
        public String quality = "PASSED";
        public String inputFingerprint = ValidationFingerprint.sha256("input");

        public Detail with(Consumer<Detail> change) {
            change.accept(this);
            return this;
        }

        public AssessmentDetail build() {
            return new AssessmentDetail(
                    contractVersion,
                    analysisId,
                    hypothesisId,
                    relationFamily,
                    candidateId,
                    1,
                    ValidationFingerprint.sha256("evaluation"),
                    new UUID(2, 2),
                    generation,
                    sourceEventId,
                    targetEventId,
                    new AssessmentDetail.EventSnapshot(
                            sourceEventId,
                            1,
                            ValidationFingerprint.sha256("facts-s"),
                            sourceEventType,
                            sourceStart,
                            sourceEnd,
                            sourceGranularity,
                            sourceLifecycle,
                            1,
                            sourceBaseline),
                    new AssessmentDetail.EventSnapshot(
                            targetEventId,
                            1,
                            ValidationFingerprint.sha256("facts-t"),
                            targetEventType,
                            targetStart,
                            targetEnd,
                            targetGranularity,
                            targetLifecycle,
                            1,
                            false),
                    inputFingerprint,
                    ValidationFingerprint.sha256("context"),
                    new AssessmentDetail.Temporal(
                            temporalRelation,
                            temporalPlausibility,
                            temporalGapSeconds,
                            temporalReasonCodes,
                            temporalPolicy),
                    recommendedType,
                    conclusion,
                    reasonCodes,
                    0.7,
                    steps,
                    links,
                    alternatives,
                    uncertaintyCodes,
                    List.of(),
                    catalog,
                    quality,
                    NOW);
        }
    }
}
