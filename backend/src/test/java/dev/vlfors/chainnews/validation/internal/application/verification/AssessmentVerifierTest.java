package dev.vlfors.chainnews.validation.internal.application.verification;

import dev.vlfors.chainnews.validation.internal.ValidationFixtures;
import dev.vlfors.chainnews.validation.internal.application.port.AssessmentDetail;
import dev.vlfors.chainnews.validation.internal.domain.CheckResult;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.ResolutionStatus;
import dev.vlfors.chainnews.validation.internal.domain.TemporalOutcome;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.SOURCE;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.SOURCE_EVIDENCE;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.TARGET_EVIDENCE;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.catalog;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.detail;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.hypothesis;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.link;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.relationClaim;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.step;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.stepLink;
import static org.assertj.core.api.Assertions.assertThat;

class AssessmentVerifierTest {
    private final AssessmentVerifier verifier = new AssessmentVerifier();

    @Test
    void strictAssessmentPassesEverySection() {
        var report = verifier.verify(hypothesis(), detail().build());

        assertThat(report.temporalOutcome()).isEqualTo(TemporalOutcome.TEMPORAL_CONFIRMED);
        assertThat(List.of(
                        report.temporal(),
                        report.evidence(),
                        report.mechanism(),
                        report.alternatives(),
                        report.consistency()))
                .allSatisfy(check -> assertThat(check.verdict()).isEqualTo(CheckResult.Verdict.PASS));
        assertThat(report.evidenceRefs()).hasSize(2).allSatisfy(ref -> {
            assertThat(ref.resolutionStatus()).isEqualTo(ResolutionStatus.RESOLVED_EXACT);
            assertThat(ref.articleId()).isNotNull();
            assertThat(ref.publisherKey()).isEqualTo("ap");
        });
        assertThat(report.alternatives().reasonCodes()).containsExactly(ReasonCode.COUNTER_EVIDENCE_NOT_FOUND);
    }

    @Test
    void unreferencedCompetingSourceEvidenceRemainsValidGroupContext() {
        var report = verifier.verify(
                hypothesis(),
                detail().with(d -> d.catalog.add(
                                catalog(UUID.randomUUID(), ValidationFingerprint.sha256("competing-source"), "other")))
                        .build());

        assertThat(report.consistency().verdict()).isEqualTo(CheckResult.Verdict.PASS);
        assertThat(report.consistency().reasonCodes()).doesNotContain(ReasonCode.ANALYSIS_DETAIL_MISMATCH);
    }

    @Test
    void groundedIntermediateEvidenceMaySupportOnlyAnExplicitMechanismStep() {
        var intermediate = UUID.randomUUID();
        var middleEvidence = ValidationFingerprint.sha256("intermediate");
        var report = verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.catalog.add(catalog(intermediate, middleEvidence, "reuters"));
                            d.steps = new ArrayList<>(List.of(
                                    step(1, "SOURCE", "m1", "SUPPORTED", SOURCE_EVIDENCE, middleEvidence),
                                    step(2, "m1", "TARGET", "SUPPORTED", middleEvidence, TARGET_EVIDENCE)));
                            d.links = new ArrayList<>(List.of(
                                    stepLink(SOURCE_EVIDENCE, 1, "STRONG"),
                                    stepLink(middleEvidence, 1, "STRONG"),
                                    stepLink(middleEvidence, 2, "STRONG"),
                                    stepLink(TARGET_EVIDENCE, 2, "STRONG")));
                        })
                        .build());

        assertThat(report.evidenceRefs())
                .filteredOn(ref -> ref.evidenceId().equals(middleEvidence))
                .hasSize(2)
                .allSatisfy(ref -> assertThat(ref.resolutionStatus()).isEqualTo(ResolutionStatus.RESOLVED_EXACT));
        assertThat(report.evidence().verdict()).isEqualTo(CheckResult.Verdict.PASS);
        assertThat(report.mechanism().verdict()).isEqualTo(CheckResult.Verdict.PASS);
        assertThat(report.consistency().reasonCodes()).doesNotContain(ReasonCode.ANALYSIS_DETAIL_MISMATCH);

        var relationLevel = verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.catalog.add(catalog(intermediate, middleEvidence, "reuters"));
                            d.links.add(relationClaim(middleEvidence));
                        })
                        .build());
        assertThat(relationLevel.evidence().reasonCodes()).contains(ReasonCode.EVIDENCE_TARGET_MISMATCH);
        assertThat(relationLevel.consistency().reasonCodes())
                .contains(ReasonCode.FOREIGN_EVIDENCE_ROLE_MISMATCH)
                .doesNotContain(ReasonCode.ANALYSIS_DETAIL_MISMATCH);
    }

    @Test
    void relationClaimForAnIntermediateLegMaySupportThatMechanismStep() {
        var intermediate = UUID.randomUUID();
        var claimEvidence = ValidationFingerprint.sha256("claim|source->intermediate");
        var base = catalog(intermediate, claimEvidence, "reuters");
        var claim = new AssessmentDetail.CatalogEvidence(
                intermediate,
                claimEvidence,
                base.mentionId(),
                base.articleId(),
                base.publisherKey(),
                claimEvidence,
                1,
                false,
                base.publishedAt(),
                "The source damaged the terminal.",
                "RELATION_CLAIM",
                UUID.randomUUID(),
                ValidationFixtures.SOURCE,
                intermediate,
                "EXPLICIT",
                false);
        var report = verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.catalog.add(claim);
                            d.steps = new ArrayList<>(List.of(
                                    step(1, "SOURCE", "m1", "SUPPORTED", SOURCE_EVIDENCE, claimEvidence),
                                    step(2, "m1", "TARGET", "SUPPORTED", TARGET_EVIDENCE)));
                            d.links = new ArrayList<>(List.of(
                                    stepLink(SOURCE_EVIDENCE, 1, "STRONG"),
                                    stepLink(claimEvidence, 1, "STRONG"),
                                    stepLink(TARGET_EVIDENCE, 2, "STRONG")));
                        })
                        .build());

        assertThat(report.evidenceRefs())
                .filteredOn(ref -> ref.evidenceId().equals(claimEvidence))
                .singleElement()
                .satisfies(ref -> assertThat(ref.resolutionStatus()).isEqualTo(ResolutionStatus.RESOLVED_EXACT));
        assertThat(report.evidence().verdict()).isEqualTo(CheckResult.Verdict.PASS);
        assertThat(report.consistency().reasonCodes()).doesNotContain(ReasonCode.ANALYSIS_DETAIL_MISMATCH);
    }

    @Test
    void articleRelationClaimResolvesExactlyOnlyForTheDirectionItStates() {
        var claimEvidence = ValidationFingerprint.sha256("claim|source->target");
        var forward = claimItem(claimEvidence, ValidationFixtures.SOURCE, ValidationFixtures.TARGET);

        var accepted = verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.catalog.add(forward);
                            d.links.set(0, relationClaim(claimEvidence));
                        })
                        .build());

        assertThat(accepted.evidenceRefs())
                .filteredOn(ref -> ref.evidenceId().equals(claimEvidence))
                .singleElement()
                .satisfies(ref -> {
                    assertThat(ref.resolutionStatus()).isEqualTo(ResolutionStatus.RESOLVED_EXACT);
                    assertThat(ref.explicitRelationClaim()).isTrue();
                    assertThat(ref.mentionId()).isEqualTo(forward.mentionId());
                });
        assertThat(accepted.evidence().verdict()).isEqualTo(CheckResult.Verdict.PASS);

        var reverseEvidence = ValidationFingerprint.sha256("claim|target->source");
        var reverse = verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.catalog.add(
                                    claimItem(reverseEvidence, ValidationFixtures.TARGET, ValidationFixtures.SOURCE));
                            d.links.add(relationClaim(reverseEvidence));
                            d.links.add(link(
                                    reverseEvidence,
                                    "CONTEXT_ONLY",
                                    "WEAKENS",
                                    "RELATION",
                                    "RELATION",
                                    "EXPLICIT",
                                    "WEAK"));
                            d.links.add(link(
                                    claimEvidence,
                                    "CONTEXT_ONLY",
                                    "CONTEXT_ONLY",
                                    "EVENT",
                                    "SOURCE",
                                    "IMPLICIT",
                                    "WEAK"));
                            d.catalog.add(forward);
                        })
                        .build());

        assertThat(reverse.evidenceRefs())
                .filteredOn(ref -> !ref.evidenceId().equals(SOURCE_EVIDENCE))
                .extracting(ref ->
                        ref.evidenceId().equals(claimEvidence) + ":" + ref.position() + ":" + ref.resolutionStatus())
                .containsExactlyInAnyOrder(
                        "false:SUPPORTS:TARGET_MISMATCH",
                        "false:WEAKENS:RESOLVED_EXACT",
                        "true:CONTEXT_ONLY:TARGET_MISMATCH");
    }

    @Test
    void pendingClaimBindingCannotEstablishExplicitTemporalOrder() {
        var evidenceId = ValidationFingerprint.sha256("claim|pending-source->target");
        var base = catalog(SOURCE, evidenceId, "coindesk");
        var pending = new AssessmentDetail.CatalogEvidence(
                SOURCE,
                evidenceId,
                base.mentionId(),
                base.articleId(),
                "coindesk",
                evidenceId,
                1,
                false,
                base.publishedAt(),
                "The strike triggered the price change.",
                "RELATION_CLAIM",
                UUID.randomUUID(),
                ValidationFixtures.SOURCE,
                ValidationFixtures.TARGET,
                "EXPLICIT",
                false,
                "PENDING_TARGET",
                false,
                true,
                "SUPPORTS");
        var assessment = detail().with(d -> {
                    d.catalog.add(pending);
                    d.links.set(0, relationClaim(evidenceId));
                })
                .build();

        var report = verifier.verify(hypothesis(), assessment);

        assertThat(AssessmentVerifier.explicitClaimOrder(assessment, report.evidenceRefs()))
                .isFalse();
    }

    private static AssessmentDetail.CatalogEvidence claimItem(String evidenceId, UUID cause, UUID effect) {
        var base = catalog(SOURCE, evidenceId, "coindesk");
        return new AssessmentDetail.CatalogEvidence(
                SOURCE,
                evidenceId,
                base.mentionId(),
                base.articleId(),
                "coindesk",
                evidenceId,
                1,
                false,
                base.publishedAt(),
                "The strike triggered the price change.",
                "RELATION_CLAIM",
                UUID.nameUUIDFromBytes(("claim" + evidenceId).getBytes()),
                cause,
                effect);
    }

    @Test
    void inventedEvidenceIsKeptAsMissingAndFailsResolution() {
        var invented = ValidationFingerprint.sha256("invented");
        var report = verifier.verify(
                hypothesis(),
                detail().with(d -> d.links.add(relationClaim(invented))).build());

        assertThat(report.evidenceRefs())
                .filteredOn(ref -> ref.evidenceId().equals(invented))
                .singleElement()
                .satisfies(ref -> {
                    assertThat(ref.resolutionStatus()).isEqualTo(ResolutionStatus.MISSING);
                    assertThat(ref.articleId()).isNull();
                });
        assertThat(report.evidence().verdict()).isEqualTo(CheckResult.Verdict.FAIL);
        assertThat(report.evidence().reasonCodes()).contains(ReasonCode.EVIDENCE_MISSING);
    }

    @Test
    void crossEventAndForeignFingerprintRefsAreMismatches() {
        var foreign = ValidationFingerprint.sha256("foreign");
        var report = verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.catalog.add(catalog(UUID.randomUUID(), foreign, "other"));
                            d.links.add(relationClaim(foreign));
                            // Target evidence claimed as evidence about the source Event.
                            d.links.add(link(
                                    TARGET_EVIDENCE,
                                    "CONTEXT_ONLY",
                                    "CONTEXT_ONLY",
                                    "EVENT",
                                    "SOURCE",
                                    "IMPLICIT",
                                    "WEAK"));
                            var tampered = catalog(SOURCE, SOURCE_EVIDENCE, "ap");
                            d.catalog.set(
                                    0,
                                    new AssessmentDetail.CatalogEvidence(
                                            tampered.eventId(),
                                            tampered.evidenceId(),
                                            tampered.mentionId(),
                                            tampered.articleId(),
                                            tampered.publisherKey(),
                                            ValidationFingerprint.sha256("other provenance"),
                                            1,
                                            false,
                                            tampered.publishedAt(),
                                            tampered.statement()));
                        })
                        .build());

        assertThat(report.evidenceRefs())
                .extracting(ref -> ref.evidenceId() + ":" + ref.targetKind() + ":" + ref.resolutionStatus())
                .contains(
                        foreign + ":RELATION:TARGET_MISMATCH",
                        TARGET_EVIDENCE + ":EVENT:TARGET_MISMATCH",
                        SOURCE_EVIDENCE + ":RELATION:FINGERPRINT_MISMATCH");
        assertThat(report.evidence().reasonCodes())
                .contains(ReasonCode.EVIDENCE_TARGET_MISMATCH, ReasonCode.EVIDENCE_FINGERPRINT_MISMATCH);
        assertThat(report.consistency().reasonCodes())
                .contains(ReasonCode.FOREIGN_EVIDENCE_ROLE_MISMATCH)
                .doesNotContain(ReasonCode.ANALYSIS_DETAIL_MISMATCH);
    }

    @Test
    void baselineEvidenceResolvesButIsNotStrict() {
        var report = verifier.verify(
                hypothesis(), detail().with(d -> d.sourceBaseline = true).build());

        assertThat(report.evidenceRefs())
                .allSatisfy(ref -> assertThat(ref.resolutionStatus()).isEqualTo(ResolutionStatus.RESOLVED_BASELINE));
        assertThat(report.evidence().verdict()).isEqualTo(CheckResult.Verdict.WARN);
        assertThat(report.evidence().reasonCodes()).containsExactly(ReasonCode.EVIDENCE_BASELINE_NOT_STRICT);
    }

    @Test
    void roleDoesNotImplyPositionAndDimensionsStayIndependent() {
        var report = verifier.verify(
                hypothesis(),
                detail().with(d -> d.links.add(link(
                                SOURCE_EVIDENCE,
                                "ALTERNATIVE_CAUSE",
                                "SUPPORTS",
                                "EVENT",
                                "SOURCE",
                                "INFERRED",
                                "WEAK")))
                        .build());

        assertThat(report.evidenceRefs())
                .filteredOn(ref -> ref.evidenceRole().name().equals("ALTERNATIVE_CAUSE"))
                .singleElement()
                .satisfies(ref -> {
                    assertThat(ref.position().name()).isEqualTo("SUPPORTS");
                    assertThat(ref.assertionMode().name()).isEqualTo("INFERRED");
                    assertThat(ref.resolutionStatus()).isEqualTo(ResolutionStatus.RESOLVED_EXACT);
                });
        assertThat(report.alternatives().reasonCodes()).containsExactly(ReasonCode.COUNTER_EVIDENCE_NOT_FOUND);
    }

    @Test
    void cycleGapWrongTargetAndUnsupportedStepsFailTheMechanism() {
        var gap = verifier.verify(
                hypothesis(),
                chain(
                        step(1, "SOURCE", "m1", "SUPPORTED", SOURCE_EVIDENCE),
                        step(3, "m1", "TARGET", "SUPPORTED", SOURCE_EVIDENCE)));
        assertThat(gap.mechanism().reasonCodes()).contains(ReasonCode.MECHANISM_BROKEN);

        var cycle = verifier.verify(
                hypothesis(),
                chain(
                        step(1, "SOURCE", "m1", "SUPPORTED", SOURCE_EVIDENCE),
                        step(2, "m1", "m1", "SUPPORTED", SOURCE_EVIDENCE),
                        step(3, "m1", "TARGET", "SUPPORTED", SOURCE_EVIDENCE)));
        assertThat(cycle.mechanism().reasonCodes()).contains(ReasonCode.MECHANISM_CYCLE);

        var wrongTarget = verifier.verify(hypothesis(), chain(step(1, "SOURCE", "m1", "SUPPORTED", SOURCE_EVIDENCE)));
        assertThat(wrongTarget.mechanism().reasonCodes()).contains(ReasonCode.MECHANISM_BROKEN);

        var weak = verifier.verify(
                hypothesis(),
                detail().with(d -> d.links.set(1, stepLink(SOURCE_EVIDENCE, 1, "WEAK")))
                        .build());
        assertThat(weak.mechanism().verdict()).isEqualTo(CheckResult.Verdict.FAIL);
        assertThat(weak.mechanism().reasonCodes()).contains(ReasonCode.MECHANISM_NOT_FULLY_GROUNDED);

        var empty = verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.steps.clear();
                            d.links.remove(1);
                        })
                        .build());
        assertThat(empty.mechanism().reasonCodes()).containsExactly(ReasonCode.MECHANISM_EMPTY);
        assertThat(empty.mechanism().verdict()).isEqualTo(CheckResult.Verdict.FAIL);
    }

    @Test
    void typedLinksAreAuthoritativeForStepEvidence() {
        var onlyListed = verifier.verify(
                hypothesis(), detail().with(d -> d.links.remove(1)).build());
        assertThat(onlyListed.mechanism().reasonCodes())
                .contains(ReasonCode.MECHANISM_EVIDENCE_MISMATCH, ReasonCode.MECHANISM_NOT_FULLY_GROUNDED);

        var extraLink = verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.catalog.add(catalog(SOURCE, ValidationFingerprint.sha256("second"), "dpa"));
                            d.links.add(stepLink(ValidationFingerprint.sha256("second"), 1, "STRONG"));
                        })
                        .build());
        assertThat(extraLink.mechanism().reasonCodes()).containsExactly(ReasonCode.MECHANISM_EVIDENCE_MISMATCH);
    }

    @Test
    void hypotheticalPartialAndContestedStepsAreBlockingWarnings() {
        var partial = verifier.verify(
                hypothesis(),
                detail().with(d -> d.steps.set(0, step(1, "SOURCE", "TARGET", "PARTIALLY_SUPPORTED", SOURCE_EVIDENCE)))
                        .build());
        assertThat(partial.mechanism().reasonCodes()).containsExactly(ReasonCode.MECHANISM_NOT_FULLY_GROUNDED);
        var contested = verifier.verify(
                hypothesis(),
                detail().with(d -> d.steps.set(0, step(1, "SOURCE", "TARGET", "CONTESTED", SOURCE_EVIDENCE)))
                        .build());
        assertThat(contested.mechanism().reasonCodes()).containsExactly(ReasonCode.CONTESTED);
    }

    @Test
    void materialCounterEvidenceAndAlternativesAreClassified() {
        var report = verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.links.add(link(
                                    TARGET_EVIDENCE,
                                    "CONTEXT_ONLY",
                                    "CONTRADICTS",
                                    "RELATION",
                                    "RELATION",
                                    "EXPLICIT",
                                    "STRONG"));
                            d.alternatives.add(new AssessmentDetail.Alternative(
                                    "Demand shock", List.of(TARGET_EVIDENCE), "COMPARABLE"));
                            d.alternatives.add(new AssessmentDetail.Alternative("Weather", List.of(), "LOWER"));
                        })
                        .build());

        assertThat(report.alternatives().reasonCodes())
                .containsExactly(
                        ReasonCode.COUNTER_EVIDENCE_MATERIAL,
                        ReasonCode.ALTERNATIVE_CAUSE_MATERIAL,
                        ReasonCode.ALTERNATIVE_CAUSE_LOWER);
    }

    @Test
    void unknownEnumsAndOlderContractsAreUnsupportedNotGuessed() {
        assertThat(verifier.verify(
                                hypothesis(),
                                detail().with(d -> d.conclusion = "PLAUSIBLE").build())
                        .facts()
                        .contractSupported())
                .isFalse();
        assertThat(verifier.verify(
                                hypothesis(),
                                detail().with(d -> d.links.set(
                                                0,
                                                link(
                                                        SOURCE_EVIDENCE,
                                                        "CORRELATION",
                                                        "SUPPORTS",
                                                        "RELATION",
                                                        "RELATION",
                                                        "EXPLICIT",
                                                        "STRONG")))
                                        .build())
                        .facts()
                        .contractSupported())
                .isFalse();
        assertThat(verifier.verify(
                                hypothesis(),
                                detail().with(d -> d.sourceGranularity = "WEEK").build())
                        .facts()
                        .contractSupported())
                .isFalse();
        var v1 = verifier.verify(
                hypothesis(), detail().with(d -> d.contractVersion = 1).build());
        assertThat(v1.facts().contractSupported()).isFalse();
        assertThat(v1.consistency().reasonCodes()).containsExactly(ReasonCode.ASSESSMENT_CONTRACT_UNSUPPORTED);
        assertThat(v1.evidenceRefs()).isEmpty();
    }

    @Test
    void unknownUpstreamCodesAreKeptAsMetadata() {
        var report = verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.reasonCodes.add("NEW_RULE");
                            d.uncertaintyCodes.add("ENTITY_AMBIGUOUS");
                        })
                        .build());

        assertThat(report.facts().unknownUpstreamCodes()).containsExactly("NEW_RULE");
        assertThat(report.facts().blockingUncertaintyCodes()).containsExactly("ENTITY_AMBIGUOUS");
        assertThat(report.consistency().reasonCodes())
                .containsExactly(ReasonCode.BLOCKING_UNCERTAINTY, ReasonCode.UNKNOWN_UPSTREAM_CODE);
    }

    @Test
    void openEventTypeIsVisibleMetadataButDoesNotBlockCausalVerification() {
        var report = verifier.verify(
                hypothesis(),
                detail().with(d -> d.sourceEventType = "UNCLASSIFIED:NET_OUTFLOW")
                        .build());

        assertThat(report.facts().upstreamReasonCodes()).contains("UNRESOLVED_CLASSIFICATION");
        assertThat(report.facts().blockingUncertaintyCodes()).isEmpty();
        assertThat(report.consistency().reasonCodes()).doesNotContain(ReasonCode.BLOCKING_UNCERTAINTY);
    }

    private static AssessmentDetail chain(AssessmentDetail.Step... steps) {
        return detail().with(d -> {
                    d.steps = List.of(steps);
                    d.links = new ArrayList<>(List.of(relationClaim(SOURCE_EVIDENCE)));
                    for (var step : steps) d.links.add(stepLink(SOURCE_EVIDENCE, step.sequence(), "MODERATE"));
                })
                .build();
    }

    /** REL-55: «Solana fell 26% over 30 days» cannot be explained by an outflow on its 29th day. */
    @Test
    void lateSourceForAnAggregateTargetIsFlagged() {
        var start = Instant.parse("2026-10-11T00:00:00Z");
        var month = new TemporalVerifier.Operand(
                start,
                start.plus(Duration.ofDays(30)),
                TemporalVerifier.Granularity.DAY,
                TemporalVerifier.Lifecycle.OCCURRED);
        var late = new TemporalVerifier.Operand(
                start.plus(Duration.ofDays(29)),
                start.plus(Duration.ofDays(30)),
                TemporalVerifier.Granularity.DAY,
                TemporalVerifier.Lifecycle.OCCURRED);
        var early = new TemporalVerifier.Operand(
                start.plus(Duration.ofDays(2)),
                start.plus(Duration.ofDays(3)),
                TemporalVerifier.Granularity.DAY,
                TemporalVerifier.Lifecycle.OCCURRED);
        var oneDay = new TemporalVerifier.Operand(
                start,
                start.plus(Duration.ofDays(1)),
                TemporalVerifier.Granularity.DAY,
                TemporalVerifier.Lifecycle.OCCURRED);

        Assertions.assertThat(AssessmentVerifier.lateSourceForAggregateTarget(late, month))
                .isTrue();
        Assertions.assertThat(AssessmentVerifier.lateSourceForAggregateTarget(early, month))
                .isFalse();
        Assertions.assertThat(AssessmentVerifier.lateSourceForAggregateTarget(late, oneDay))
                .as("a one-day target is not an aggregate")
                .isFalse();
    }
}
