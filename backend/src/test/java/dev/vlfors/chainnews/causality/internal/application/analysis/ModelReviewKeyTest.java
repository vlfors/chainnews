package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** REL-61: the review key follows the pair question, not the group around it. */
class ModelReviewKeyTest {
    private static final UUID SOURCE = new UUID(0, 1);
    private static final UUID TARGET = new UUID(0, 2);

    @Test
    void sameQuestionInAnotherGroupHasTheSameKey() {
        var first = key(detail("group-a", "UNDETERMINED", "fs", "m1"), CausalModelTier.TERRA, "p1");
        var regrouped = key(detail("group-b", "UNDETERMINED", "fs", "m1"), CausalModelTier.TERRA, "p1");

        assertThat(regrouped).isEqualTo(first);
    }

    @Test
    void anotherAnswerFactsEvidenceTierOrPromptIsAnotherQuestion() {
        var base = key(detail("g", "UNDETERMINED", "fs", "m1"), CausalModelTier.TERRA, "p1");

        assertThat(key(detail("g", "SUPPORTED", "fs", "m1"), CausalModelTier.TERRA, "p1"))
                .isNotEqualTo(base);
        assertThat(key(detail("g", "UNDETERMINED", "fs2", "m1"), CausalModelTier.TERRA, "p1"))
                .isNotEqualTo(base);
        assertThat(key(detail("g", "UNDETERMINED", "fs", "m2"), CausalModelTier.TERRA, "p1"))
                .isNotEqualTo(base);
        assertThat(key(detail("g", "UNDETERMINED", "fs", "m1"), CausalModelTier.SOL, "p1"))
                .isNotEqualTo(base);
        assertThat(key(detail("g", "UNDETERMINED", "fs", "m1"), CausalModelTier.TERRA, "p2"))
                .isNotEqualTo(base);
    }

    @Test
    void aLegacyKeyNeverSatisfiesAFinalVerdictKey() {
        var detail = detail("g", "UNDETERMINED", "fs", "m1");
        var legacy =
                ModelReviewKey.of(detail, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of());
        var next =
                ModelReviewKey.v2(detail, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of());

        assertThat(next).isNotEqualTo(legacy);
        var current = ModelReviewKey.v3(
                detail, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of(), REPORT);
        assertThat(current).isNotEqualTo(next).isNotEqualTo(legacy);
        assertThat(ModelReviewKey.ofReview(
                        detail, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of(), REPORT))
                .isEqualTo(current);
    }

    @Test
    void anUnresolvedBindingChangesTheFinalVerdictKeyAndNamesThePart() {
        var bound = detail("g", "UNDETERMINED", "fs", "m1");
        var at = Instant.parse("2026-11-11T00:00:00Z");
        var pending = new CausalAnalysisDetail.CatalogEvidence(
                SOURCE,
                "e1",
                UUID.nameUUIDFromBytes("m1".getBytes()),
                new UUID(0, 9),
                "AP",
                "prov",
                1,
                false,
                at,
                "Statement",
                "MENTION",
                null,
                null,
                null,
                "PROPOSITION_PENDING_BINDING",
                false);
        var unresolved = detail("g", "UNDETERMINED", "fs", "m1", List.of(), pending);

        assertThat(ModelReviewKey.v2(
                        unresolved, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of()))
                .isNotEqualTo(ModelReviewKey.v2(
                        bound, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of()));
        assertThat(ModelReviewKey.changedV2Part(
                        bound,
                        unresolved,
                        CausalModelTier.TERRA,
                        "model",
                        "p1",
                        ModelReviewKey.FINAL_SCHEMA,
                        List.of()))
                .isEqualTo("catalog");
        assertThat(ModelReviewKey.changedV2Part(
                        bound, bound, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of()))
                .isNull();
    }

    @Test
    void changedCounterEvidenceChangesOnlyTheFinalVerdictKey() {
        var detail = detail("g", "UNDETERMINED", "fs", "m1");
        var countered = detail(
                "g",
                "UNDETERMINED",
                "fs",
                "m1",
                List.of(new CausalAnalysisDetail.EvidenceLink("e1", "COUNTER", null, null, null, null, null, null)));

        assertThat(ModelReviewKey.of(countered, CausalModelTier.TERRA, "model", "p1", "schema", List.of()))
                .isEqualTo(ModelReviewKey.of(detail, CausalModelTier.TERRA, "model", "p1", "schema", List.of()));
        assertThat(ModelReviewKey.v2(
                        countered, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of()))
                .isNotEqualTo(ModelReviewKey.v2(
                        detail, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of()));
    }

    @Test
    void promptInputChangesTheV3KeyAndAPerRunIdDoesNot() {
        var base = detail("g", "UNDETERMINED", "fs", "m1");
        var described = withMechanism(base, "prices fell");
        var renamed = withMechanism(base, "export ban");
        assertThat(ModelReviewKey.v2(
                        described, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of()))
                .isEqualTo(ModelReviewKey.v2(
                        renamed, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of()));
        assertThat(ModelReviewKey.changedV3Part(
                        described,
                        renamed,
                        CausalModelTier.TERRA,
                        "model",
                        "p1",
                        ModelReviewKey.FINAL_SCHEMA,
                        List.of(),
                        REPORT,
                        REPORT))
                .isEqualTo("mechanism");

        var weather = withAlternative(base, "weather");
        var demand = withAlternative(base, "demand");
        assertThat(ModelReviewKey.changedV3Part(
                        weather,
                        demand,
                        CausalModelTier.TERRA,
                        "model",
                        "p1",
                        ModelReviewKey.FINAL_SCHEMA,
                        List.of(),
                        REPORT,
                        REPORT))
                .isEqualTo("alternatives");

        var prose = withLink(base, "e1", "WEAKENS", "because of the port");
        var sameProse = withLink(base, "e1", "WEAKENS", "a different sentence");
        var otherPosition = withLink(base, "e1", "SUPPORTS", "because of the port");
        assertThat(ModelReviewKey.changedV3Part(
                        prose,
                        sameProse,
                        CausalModelTier.TERRA,
                        "model",
                        "p1",
                        ModelReviewKey.FINAL_SCHEMA,
                        List.of(),
                        REPORT,
                        REPORT))
                .isNull();
        assertThat(ModelReviewKey.changedV3Part(
                        prose,
                        otherPosition,
                        CausalModelTier.TERRA,
                        "model",
                        "p1",
                        ModelReviewKey.FINAL_SCHEMA,
                        List.of(),
                        REPORT,
                        REPORT))
                .isEqualTo("evidenceLinks");

        var movedId = withLink(withCatalogId(base, "e9"), "e9", "WEAKENS", "because of the port");
        assertThat(ModelReviewKey.v3(
                        prose, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of(), REPORT))
                .isEqualTo(ModelReviewKey.v3(
                        movedId, CausalModelTier.TERRA, "model", "p1", ModelReviewKey.FINAL_SCHEMA, List.of(), REPORT));

        assertThat(ModelReviewKey.changedV3Part(
                        base,
                        base,
                        CausalModelTier.TERRA,
                        "model",
                        "p1",
                        ModelReviewKey.FINAL_SCHEMA,
                        List.of(),
                        REPORT,
                        report("FAIL", "analysis-a")))
                .isEqualTo("verification");
        assertThat(ModelReviewKey.v3(
                        base,
                        CausalModelTier.TERRA,
                        "model",
                        "p1",
                        ModelReviewKey.FINAL_SCHEMA,
                        List.of(),
                        report("PASS", "analysis-a")))
                .isEqualTo(ModelReviewKey.v3(
                        base,
                        CausalModelTier.TERRA,
                        "model",
                        "p1",
                        ModelReviewKey.FINAL_SCHEMA,
                        List.of(),
                        report("PASS", "analysis-b")));
    }

    private static final String REPORT = report("PASS", "analysis-a");

    private static String report(String temporalVerdict, String analysisId) {
        return "verification-v1|INDETERMINATE|temporal=" + temporalVerdict
                + ":LATE|evidence=PASS:|mechanism=PASS:|alternatives=PASS:|consistency=PASS:";
    }

    private static CausalAnalysisDetail withMechanism(CausalAnalysisDetail detail, String change) {
        return copy(
                detail,
                List.of(new CausalAnalysisDetail.MechanismStep(
                        1, "step", "cause", "effect", change, List.of("e1"), "SUPPORTED", List.of())),
                detail.evidenceLinks(),
                detail.alternativeCauses(),
                detail.evidenceCatalog());
    }

    private static CausalAnalysisDetail withAlternative(CausalAnalysisDetail detail, String description) {
        return copy(
                detail,
                detail.mechanismChain(),
                detail.evidenceLinks(),
                List.of(new CausalAnalysisDetail.AlternativeCause(description, List.of("e1"), "LOWER")),
                detail.evidenceCatalog());
    }

    private static CausalAnalysisDetail withLink(
            CausalAnalysisDetail detail, String evidenceId, String position, String rationale) {
        return copy(
                detail,
                detail.mechanismChain(),
                List.of(new CausalAnalysisDetail.EvidenceLink(
                        evidenceId, "COUNTER", position, "RELATION", "pair", "EXPLICIT", "HIGH", rationale)),
                detail.alternativeCauses(),
                detail.evidenceCatalog());
    }

    private static CausalAnalysisDetail withCatalogId(CausalAnalysisDetail detail, String evidenceId) {
        var item = detail.evidenceCatalog().getFirst();
        var renamed = new CausalAnalysisDetail.CatalogEvidence(
                item.eventId(),
                evidenceId,
                item.mentionId(),
                item.articleId(),
                item.publisherKey(),
                item.provenanceFingerprint(),
                item.membershipVersion(),
                item.baseline(),
                item.publishedAt(),
                item.statement(),
                item.kind(),
                item.claimId(),
                item.causeEventId(),
                item.effectEventId(),
                item.claimKind(),
                item.hedged());
        return copy(
                detail, detail.mechanismChain(), detail.evidenceLinks(), detail.alternativeCauses(), List.of(renamed));
    }

    private static CausalAnalysisDetail copy(
            CausalAnalysisDetail detail,
            List<CausalAnalysisDetail.MechanismStep> mechanism,
            List<CausalAnalysisDetail.EvidenceLink> links,
            List<CausalAnalysisDetail.AlternativeCause> alternatives,
            List<CausalAnalysisDetail.CatalogEvidence> catalog) {
        return new CausalAnalysisDetail(
                detail.contractVersion(),
                detail.analysisId(),
                detail.batchId(),
                detail.targetGroupId(),
                detail.hypothesisId(),
                detail.relationFamily(),
                detail.candidateId(),
                detail.candidateLifecycleVersion(),
                detail.evaluationFingerprint(),
                detail.runId(),
                detail.targetGeneration(),
                detail.sourceEventId(),
                detail.targetEventId(),
                detail.source(),
                detail.target(),
                detail.analysisVersion(),
                detail.groupInputFingerprint(),
                detail.inputFingerprint(),
                detail.contextFingerprint(),
                detail.temporal(),
                detail.recommendedRelationType(),
                detail.assessmentConclusion(),
                detail.reasonCodes(),
                detail.confidence(),
                mechanism,
                links,
                alternatives,
                detail.assumptions(),
                detail.uncertaintyCodes(),
                detail.uncertainties(),
                detail.rationale(),
                catalog,
                detail.qualityStatus(),
                detail.analyzer(),
                detail.reusedFromAnalysisId(),
                detail.completedAt(),
                detail.correlationId(),
                detail.causationId(),
                detail.retrievedMechanisms());
    }

    private static String key(CausalAnalysisDetail detail, CausalModelTier tier, String prompt) {
        return ModelReviewKey.of(detail, tier, "model", prompt, "schema", List.of("UNDETERMINED_REQUIRES_REVIEW"));
    }

    private static CausalAnalysisDetail detail(String group, String conclusion, String sourceFacts, String mention) {
        return detail(group, conclusion, sourceFacts, mention, List.of());
    }

    private static CausalAnalysisDetail detail(
            String group,
            String conclusion,
            String sourceFacts,
            String mention,
            List<CausalAnalysisDetail.EvidenceLink> links) {
        var at = Instant.parse("2026-11-11T00:00:00Z");
        return detail(
                group,
                conclusion,
                sourceFacts,
                mention,
                links,
                new CausalAnalysisDetail.CatalogEvidence(
                        SOURCE,
                        "e1",
                        UUID.nameUUIDFromBytes(mention.getBytes()),
                        new UUID(0, 9),
                        "AP",
                        "prov",
                        1,
                        false,
                        at,
                        "Statement"));
    }

    private static CausalAnalysisDetail detail(
            String group,
            String conclusion,
            String sourceFacts,
            String mention,
            List<CausalAnalysisDetail.EvidenceLink> links,
            CausalAnalysisDetail.CatalogEvidence catalog) {
        var at = Instant.parse("2026-11-11T00:00:00Z");
        var source = new CausalAnalysisDetail.EventSnapshot(
                SOURCE, 1, sourceFacts, "STRIKE", at, at.plusSeconds(60), "DAY", "OCCURRED", 1, 1, "es", false);
        var target = new CausalAnalysisDetail.EventSnapshot(
                TARGET, 1, "ft", "PRICE", at, at.plusSeconds(60), "DAY", "OCCURRED", 1, 1, "et", false);
        return new CausalAnalysisDetail(
                2,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                new UUID(0, 5),
                "INFLUENCE",
                new UUID(0, 6),
                1,
                "eval",
                UUID.randomUUID(),
                1,
                SOURCE,
                TARGET,
                source,
                target,
                "causal-analysis-v2",
                "group-input-" + group,
                "input-" + group,
                "context-" + group,
                new CausalAnalysisDetail.Temporal("BEFORE", "COMPATIBLE", 1L, List.of(), "causal-temporal-v1"),
                "CONTRIBUTES_TO",
                conclusion,
                List.of(),
                null,
                List.of(),
                links,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                "free text of " + group,
                List.of(catalog),
                "PASSED",
                null,
                null,
                at,
                UUID.randomUUID(),
                UUID.randomUUID(),
                List.of());
    }
}
