package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CausalBenchmarkFinalPathReviewExecutorTest {
    private static final UUID SOURCE = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID TARGET = UUID.fromString("10000000-0000-0000-0000-000000000002");
    private static final UUID SECOND_TARGET = UUID.fromString("10000000-0000-0000-0000-000000000003");
    private static final String SOURCE_EVIDENCE = "20000000-0000-0000-0000-000000000001";
    private static final String TARGET_EVIDENCE = "20000000-0000-0000-0000-000000000002";

    @Test
    void lunaAndTerraAgreementCompletesWithoutSolAndProducesConfirmedOverlay() {
        var roles = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Role>();
        var journal = new RecordingJournal();
        var executor = executor(
                (role, dossier, prior) -> {
                    roles.add(role);
                    return response(role, accept(role));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                true);

        var result = executor.execute(batch());

        assertThat(result.execution()).isEqualTo("COMPLETED");
        assertThat(roles)
                .containsExactly(
                        CausalBenchmarkFinalPathReviewExecutor.Role.LUNA,
                        CausalBenchmarkFinalPathReviewExecutor.Role.TERRA);
        assertThat(result.reviewedLegs()).singleElement().satisfies(review -> {
            assertThat(review.confirmed()).isTrue();
            assertThat(review.causeEventId()).isEqualTo(SOURCE);
            assertThat(review.effectEventId()).isEqualTo(TARGET);
        });
        assertThat(journal.reports).isNotEmpty();
        assertThat(journal.reports.getLast())
                .containsEntry("execution", "COMPLETED")
                .containsEntry("confirmedLegCount", 1L);
    }

    @Test
    void atomicDossierExposesArticleIdentityAndRelationEvidenceWithoutWeakeningEndpointGrounding() {
        var base = dossier();
        var relationId = UUID.fromString("30000000-0000-0000-0000-000000000001");
        var articleId = UUID.fromString("40000000-0000-0000-0000-000000000001");
        var source = new CausalBenchmarkFinalPathReviewExecutor.EventSnapshot(
                SOURCE,
                "DISASTER",
                base.source().timeStart(),
                base.source().timeEndExclusive(),
                List.of(new CausalBenchmarkFinalPathReviewExecutor.Evidence(
                        SOURCE_EVIDENCE,
                        SOURCE,
                        "Publisher A",
                        "2026-11-02T12:00:00Z",
                        "A tsunami damaged freight terminals.",
                        articleId,
                        "en",
                        "a".repeat(64))));
        var target = new CausalBenchmarkFinalPathReviewExecutor.EventSnapshot(
                TARGET,
                "SUPPLY_RESTRICTION",
                base.target().timeStart(),
                base.target().timeEndExclusive(),
                List.of(new CausalBenchmarkFinalPathReviewExecutor.Evidence(
                        TARGET_EVIDENCE,
                        TARGET,
                        "Publisher A",
                        "2026-11-02T12:00:00Z",
                        "The damage delayed material deliveries.",
                        articleId,
                        "en",
                        "b".repeat(64))));
        var relation = new CausalBenchmarkFinalPathReviewExecutor.RelationEvidence(
                relationId.toString(),
                relationId,
                SOURCE,
                TARGET,
                articleId,
                "Publisher A",
                "2026-11-02T12:00:00Z",
                "PROPOSITION",
                "therefore",
                "AUTHOR",
                "damaged terminals delayed deliveries",
                "The damage therefore delayed deliveries.",
                "PENDING_EFFECT_BINDING",
                false);
        var articleContext = new CausalBenchmarkFinalPathReviewExecutor.ArticleContext(
                "article:" + articleId,
                articleId,
                "Publisher A",
                "2026-11-02T12:00:00Z",
                "Tokyo freight disruption",
                "A tsunami damaged freight terminals and delayed deliveries.",
                List.of(SOURCE_EVIDENCE, TARGET_EVIDENCE),
                List.of(relationId.toString()));
        var enriched = new CausalBenchmarkFinalPathReviewExecutor.Dossier(
                base.leg(),
                source,
                target,
                List.of(relation),
                List.of(articleContext),
                base.discovery(),
                "c".repeat(64));
        var executor = new CausalBenchmarkFinalPathReviewExecutor(
                ignored -> enriched,
                (role, dossier, prior) -> {
                    assertThat(dossier.allowedEvidenceIds())
                            .contains(SOURCE_EVIDENCE, TARGET_EVIDENCE, relationId.toString(), "article:" + articleId);
                    assertThat(dossier.report()).containsEntry("dossierFingerprint", "c".repeat(64));
                    assertThat(dossier.relationEvidence()).singleElement().satisfies(item -> {
                        assertThat(item.articleId()).isEqualTo(articleId);
                        assertThat(item.canonical()).isFalse();
                    });
                    assertThat(dossier.articleContexts())
                            .singleElement()
                            .extracting(CausalBenchmarkFinalPathReviewExecutor.ArticleContext::articleId)
                            .isEqualTo(articleId);
                    return response(role, """
                    {"role":"%s","outcome":"ACCEPT","relationType":"CONTRIBUTES_TO",
                     "evidenceLevel":"SUPPORTED","confidence":0.86,"reasonCodes":["ARTICLE_MECHANISM"],
                     "evidenceIds":["%s","%s","%s"],"rationale":"The article grounds the adjacent leg.",
                     "structuredAssessment":%s}
                    """.formatted(
                                    role, SOURCE_EVIDENCE, TARGET_EVIDENCE, relationId, acceptedAssessment()));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                JsonMapper.builder().build(),
                true);

        var result = executor.execute(batch());

        assertThat(result.execution()).isEqualTo("COMPLETED");
        assertThat(result.reviewedLegs())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathAudit.ReviewedLeg::confirmed)
                .isEqualTo(true);
    }

    @Test
    void semanticConflictCallsSolExactlyOnce() {
        var roles = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Role>();
        var executor = executor(
                (role, dossier, prior) -> {
                    roles.add(role);
                    assertThat(prior).hasSize(role == CausalBenchmarkFinalPathReviewExecutor.Role.SOL ? 2 : 0);
                    if (role == CausalBenchmarkFinalPathReviewExecutor.Role.SOL) {
                        var fields = (Map<?, ?>) CausalBenchmarkFinalPathReviewExecutor.disagreementMatrix(prior)
                                .get("fields");
                        assertThat(fields.containsKey("outcome")).isTrue();
                        assertThat(fields.containsKey("concreteMechanism")).isTrue();
                    }
                    return response(
                            role,
                            role == CausalBenchmarkFinalPathReviewExecutor.Role.TERRA ? reject(role) : accept(role));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                true);

        var result = executor.execute(batch());

        assertThat(result.execution()).isEqualTo("COMPLETED");
        assertThat(roles)
                .containsExactly(
                        CausalBenchmarkFinalPathReviewExecutor.Role.LUNA,
                        CausalBenchmarkFinalPathReviewExecutor.Role.TERRA,
                        CausalBenchmarkFinalPathReviewExecutor.Role.SOL);
        assertThat(result.reviewedLegs())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathAudit.ReviewedLeg::confirmed)
                .isEqualTo(true);
    }

    @Test
    void acceptWithUnknownCarrierContinuityIsNotAllowedToBypassTheStructuredGate() {
        var executor = executor(
                (role, dossier, prior) -> response(role, """
                {"role":"%s","outcome":"ACCEPT","relationType":"CONTRIBUTES_TO",
                 "evidenceLevel":"SUPPORTED","confidence":0.82,"reasonCodes":["CASE_MECHANISM"],
                 "evidenceIds":["%s","%s"],"rationale":"Carrier continuity was not established.",
                 "structuredAssessment":{
                   "sourceGrounding":"SUPPORTED","targetGrounding":"SUPPORTED",
                   "temporalOrder":"SUPPORTED","concreteMechanism":"SUPPORTED",
                   "carrierContinuity":"UNKNOWN","contradiction":"ABSENT",
                   "materialAlternative":"ABSENT","contradictionEvidenceIds":[],
                   "materialAlternativeEvidenceIds":[]}}
                """.formatted(role, SOURCE_EVIDENCE, TARGET_EVIDENCE)),
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                true);

        var result = executor.execute(batch());

        assertThat(result.execution()).isEqualTo("COMPLETED");
        assertThat(result.calls()).hasSize(1);
        assertThat(result.reviewedLegs())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathAudit.ReviewedLeg::state)
                .isEqualTo(CausalBenchmarkFinalPathAudit.LegState.UNRESOLVED);
        assertThat(result.results())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathReviewExecutor.LegResult::failure)
                .asString()
                .contains("ACCEPT requires grounded endpoints");
    }

    @Test
    void absenceOfAnExplicitCausalSentenceCannotDeferAnOtherwiseSupportedImplicitLeg() {
        var executor = executor(
                (role, dossier, prior) ->
                        response(role, """
                {"role":"%s","outcome":"DEFER","relationType":null,
                 "evidenceLevel":"HYPOTHESIZED","confidence":0.62,
                 "reasonCodes":["NO_EXPLICIT_CAUSAL_SENTENCE"],
                 "evidenceIds":["%s","%s"],
                 "rationale":"The case has no sentence explicitly saying that A caused B.",
                 "structuredAssessment":%s}
                """.formatted(role, SOURCE_EVIDENCE, TARGET_EVIDENCE, acceptedAssessment())),
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                true);

        var result = executor.execute(batch());

        assertThat(result.calls()).hasSize(1);
        assertThat(result.reviewedLegs())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathAudit.ReviewedLeg::state)
                .isEqualTo(CausalBenchmarkFinalPathAudit.LegState.UNRESOLVED);
        assertThat(result.results())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathReviewExecutor.LegResult::failure)
                .asString()
                .contains("DEFER requires a named unknown material dimension");
    }

    @Test
    void materialAlternativeCannotBeDeclaredPresentWithoutDossierEvidence() {
        var executor = executor(
                (role, dossier, prior) -> response(role, """
                {"role":"%s","outcome":"DEFER","relationType":null,
                 "evidenceLevel":"HYPOTHESIZED","confidence":0.55,
                 "reasonCodes":["MATERIAL_ALTERNATIVE"],
                 "evidenceIds":["%s","%s"],"rationale":"An alternative was asserted without evidence.",
                 "structuredAssessment":{
                   "sourceGrounding":"SUPPORTED","targetGrounding":"SUPPORTED",
                   "temporalOrder":"SUPPORTED","concreteMechanism":"SUPPORTED",
                   "carrierContinuity":"SUPPORTED","contradiction":"ABSENT",
                   "materialAlternative":"PRESENT","contradictionEvidenceIds":[],
                   "materialAlternativeEvidenceIds":[]}}
                """.formatted(role, SOURCE_EVIDENCE, TARGET_EVIDENCE)),
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                true);

        var result = executor.execute(batch());

        assertThat(result.calls()).hasSize(1);
        assertThat(result.results())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathReviewExecutor.LegResult::failure)
                .asString()
                .contains("present material alternative requires dossier evidence");
    }

    @Test
    void budgetStopPreventsTheNextRoleAndCannotConfirmTheLeg() {
        var admitted = new AtomicInteger();
        var gate = new CausalBenchmarkFinalPathReviewExecutor.DispatchGate() {
            @Override
            public void beforeCall(
                    CausalBenchmarkFinalPathReviewExecutor.Role role, CausalBenchmarkFinalPathAudit.ReviewLeg leg) {
                if (admitted.incrementAndGet() > 1) {
                    throw new CausalBenchmarkFinalPathReviewExecutor.ReviewHalted("FINAL_PATH_USD_LIMIT");
                }
            }
        };
        var executor = executor(
                (role, dossier, prior) -> response(role, accept(role)),
                gate,
                CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                true);

        var result = executor.execute(batch());

        assertThat(result.execution()).isEqualTo("PARTIAL_TECHNICAL_STOP");
        assertThat(result.stopReason()).isEqualTo("FINAL_PATH_USD_LIMIT");
        assertThat(result.calls()).hasSize(1);
        assertThat(result.reviewedLegs()).isEmpty();
        assertThat(result.results())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathReviewExecutor.LegResult::status)
                .isEqualTo("TECHNICAL_BLOCKED");
    }

    @Test
    void localBudgetRefusalBeforeDispatchCanBeSafelyContinuedLater() {
        var admitted = new AtomicInteger();
        var journal = new RecordingJournal();
        var gate = new CausalBenchmarkFinalPathReviewExecutor.DispatchGate() {
            @Override
            public void beforeCall(
                    CausalBenchmarkFinalPathReviewExecutor.Role role, CausalBenchmarkFinalPathAudit.ReviewLeg leg) {
                if (admitted.incrementAndGet() > 1) {
                    throw new CausalBenchmarkFinalPathReviewExecutor.ReviewHalted("FINAL_PATH_USD_LIMIT");
                }
            }
        };
        executor((role, dossier, prior) -> response(role, accept(role)), gate, journal, true)
                .execute(batch());

        var resumedRoles = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Role>();
        var resumedExecutor = executor(
                (role, dossier, prior) -> {
                    resumedRoles.add(role);
                    return response(role, accept(role));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                true);
        var resumed = resumedExecutor.execute(resumedExecutor.prepareFromJournal());

        assertThat(resumed.execution()).isEqualTo("COMPLETED");
        assertThat(resumedRoles).containsExactly(CausalBenchmarkFinalPathReviewExecutor.Role.TERRA);
        assertThat(resumed.calls()).hasSize(2);
    }

    @Test
    void invalidPaidResponseIsUnresolvedWhenTheReviewerCannotRepairEvidence() {
        var calls = new AtomicInteger();
        var executor = executor(
                (role, dossier, prior) ->
                        response(role, """
                {"role":"%s","outcome":"ACCEPT","relationType":null,"evidenceLevel":"SUPPORTED",
                 "confidence":0.8,"reasonCodes":["CASE_MECHANISM"],
                 "evidenceIds":["%s","%s"],"rationale":"Broken response."}
                """.formatted(role, SOURCE_EVIDENCE, TARGET_EVIDENCE + calls.incrementAndGet())),
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                true);

        var result = executor.execute(batch());

        assertThat(result.execution()).isEqualTo("COMPLETED");
        assertThat(result.stopReason()).isNull();
        assertThat(result.calls()).hasSize(1);
        assertThat(result.reviewedLegs()).singleElement().satisfies(review -> {
            assertThat(review.confirmed()).isFalse();
            assertThat(review.state()).isEqualTo(CausalBenchmarkFinalPathAudit.LegState.UNRESOLVED);
        });
        assertThat(result.results()).singleElement().satisfies(row -> {
            assertThat(row.status()).isEqualTo("COMPLETED");
            assertThat(row.failure()).contains("ReviewContractFailure");
            assertThat(row.finalDecision().reasonCodes()).containsExactly("REVIEW_CONTRACT_FAILURE");
        });
        assertThat(result.report()).containsEntry("contractFailureLegCount", 1L);
    }

    @Test
    void semanticContractFailureNeverUsesTheCitationRepairAllowance() {
        var repairCalls = new AtomicInteger();
        var reviewer = new CausalBenchmarkFinalPathReviewExecutor.RoleReviewer() {
            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse review(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    List<CausalBenchmarkFinalPathReviewExecutor.Decision> priorDecisions) {
                return response(role, """
                        {"role":"%s","outcome":"ACCEPT","relationType":null,"evidenceLevel":"SUPPORTED",
                         "confidence":0.8,"reasonCodes":["CASE_MECHANISM"],
                         "evidenceIds":["outside-dossier"],"rationale":"Broken semantic response."}
                        """.formatted(role));
            }

            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse repairEvidence(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    CausalBenchmarkFinalPathReviewExecutor.Decision originalDecision,
                    List<String> invalidEvidenceIds) {
                repairCalls.incrementAndGet();
                return response(
                        role, repair(originalDecision.callId(), invalidEvidenceIds.getFirst(), TARGET_EVIDENCE));
            }
        };

        var result = executor(
                        reviewer,
                        CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                        CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                        true)
                .execute(batch());

        assertThat(repairCalls).hasValue(0);
        assertThat(result.calls()).hasSize(1);
        assertThat(result.reviewedLegs())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathAudit.ReviewedLeg::state)
                .isEqualTo(CausalBenchmarkFinalPathAudit.LegState.UNRESOLVED);
    }

    @Test
    void invalidPaidResponseDoesNotAbortUnrelatedLegs() {
        var first = batch().legs().getFirst();
        var second = new CausalBenchmarkFinalPathAudit.ReviewLeg(
                SOURCE, SECOND_TARGET, "discovery-2", "DISCOVERY", "SELECTED:SEARCH", List.of("I03"));
        var roles = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Role>();
        var executor = new CausalBenchmarkFinalPathReviewExecutor(
                this::dossierFor,
                (role, dossier, prior) -> {
                    roles.add(role);
                    if (dossier.leg().equals(first)) {
                        return response(role, """
                        {"role":"%s","outcome":"ACCEPT","relationType":"CAUSES",
                         "evidenceLevel":"SUPPORTED","confidence":0.8,"reasonCodes":["CASE_MECHANISM"],
                         "evidenceIds":["outside-dossier"],"rationale":"Broken response."}
                        """.formatted(role));
                    }
                    return response(role, accept(role, dossier));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                JsonMapper.builder().build(),
                true);

        var result = executor.execute(new CausalBenchmarkFinalPathAudit.ReviewBatch(List.of(first, second)));

        assertThat(result.execution()).isEqualTo("COMPLETED");
        assertThat(roles)
                .containsExactly(
                        CausalBenchmarkFinalPathReviewExecutor.Role.LUNA,
                        CausalBenchmarkFinalPathReviewExecutor.Role.LUNA,
                        CausalBenchmarkFinalPathReviewExecutor.Role.TERRA);
        assertThat(result.reviewedLegs())
                .filteredOn(CausalBenchmarkFinalPathAudit.ReviewedLeg::confirmed)
                .singleElement()
                .extracting(CausalBenchmarkFinalPathAudit.ReviewedLeg::effectEventId)
                .isEqualTo(SECOND_TARGET);
        assertThat(result.reviewedLegs())
                .filteredOn(review -> !review.confirmed())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathAudit.ReviewedLeg::effectEventId)
                .isEqualTo(TARGET);
    }

    @Test
    void localTransportLimitBlocksOnlyItsLegAndTheBatchContinues() {
        var first = batch().legs().getFirst();
        var second = new CausalBenchmarkFinalPathAudit.ReviewLeg(
                SOURCE, SECOND_TARGET, "discovery-2", "DISCOVERY", "SELECTED:SEARCH", List.of("I03"));
        var roles = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Role>();
        var executor = new CausalBenchmarkFinalPathReviewExecutor(
                this::dossierFor,
                (role, dossier, prior) -> {
                    roles.add(role);
                    if (dossier.leg().equals(first)) {
                        throw new CausalBenchmarkFinalPathReviewExecutor.ReviewHalted("FINAL_PATH_PROVIDER_TIMEOUT");
                    }
                    return response(role, accept(role, dossier));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                JsonMapper.builder().build(),
                true);

        var result = executor.execute(new CausalBenchmarkFinalPathAudit.ReviewBatch(List.of(first, second)));

        assertThat(result.execution()).isEqualTo("PARTIAL_TECHNICAL_STOP");
        assertThat(result.stopReason()).isEqualTo("FINAL_PATH_PROVIDER_TIMEOUT");
        assertThat(roles)
                .containsExactly(
                        CausalBenchmarkFinalPathReviewExecutor.Role.LUNA,
                        CausalBenchmarkFinalPathReviewExecutor.Role.LUNA,
                        CausalBenchmarkFinalPathReviewExecutor.Role.TERRA);
        assertThat(result.results())
                .filteredOn(row -> row.leg().equals(first))
                .singleElement()
                .extracting(CausalBenchmarkFinalPathReviewExecutor.LegResult::status)
                .isEqualTo("TECHNICAL_BLOCKED");
        assertThat(result.reviewedLegs())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathAudit.ReviewedLeg::effectEventId)
                .isEqualTo(SECOND_TARGET);
    }

    @Test
    void savedInvalidResponseBecomesUnresolvedWithoutPayingAgain() {
        var journal = new InterruptingJournal(report -> providerCallCount(report) == 1 && decisionCount(report) == 0);
        var invalid = executor(
                (role, dossier, prior) -> response(role, """
                {"role":"%s","outcome":"ACCEPT","relationType":"CAUSES",
                 "evidenceLevel":"SUPPORTED","confidence":0.8,"reasonCodes":["CASE_MECHANISM"],
                 "evidenceIds":["outside-dossier"],"rationale":"Broken response."}
                """.formatted(role)),
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                true);

        assertThat(invalid.execute(batch()).execution()).isEqualTo("PARTIAL_TECHNICAL_STOP");
        var resumedCalls = new AtomicInteger();
        var resumedExecutor = executor(
                (role, dossier, prior) -> {
                    resumedCalls.incrementAndGet();
                    return response(role, accept(role));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                true);

        var resumed = resumedExecutor.execute(resumedExecutor.prepareFromJournal());

        assertThat(resumed.execution()).isEqualTo("COMPLETED");
        assertThat(resumedCalls).hasValue(0);
        assertThat(resumed.reviewedLegs())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathAudit.ReviewedLeg::state)
                .isEqualTo(CausalBenchmarkFinalPathAudit.LegState.UNRESOLVED);
        assertThat(resumed.report()).containsEntry("contractFailureLegCount", 1L);
    }

    @Test
    void preparationPersistsDossierAndReservesFourCallsPerUniqueLeg() {
        var loaded = new AtomicInteger();
        var journal = new RecordingJournal();
        var executor = new CausalBenchmarkFinalPathReviewExecutor(
                ignored -> {
                    loaded.incrementAndGet();
                    return dossier();
                },
                (role, dossier, prior) -> response(role, accept(role)),
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                JsonMapper.builder().build(),
                true);

        var prepared = executor.prepare(batch());

        assertThat(loaded).hasValue(1);
        assertThat(prepared.maximumRemainingCalls()).isEqualTo(4);
        assertThat(prepared.results()).singleElement().satisfies(row -> {
            assertThat(row.dossier()).isNotNull();
            assertThat(row.status()).isEqualTo("PENDING");
        });
        assertThat(journal.load()).containsEntry("execution", "PREPARED").containsEntry("maximumRemainingCalls", 4L);
    }

    @Test
    void resumeAfterSavedResponseDoesNotPayForLunaTwice() {
        var journal = new InterruptingJournal(report -> providerCallCount(report) == 1 && decisionCount(report) == 0);
        var firstCalls = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Role>();
        var first = executor(
                (role, dossier, prior) -> {
                    firstCalls.add(role);
                    return response(role, accept(role));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                true);

        var interrupted = first.execute(batch());
        assertThat(interrupted.execution()).isEqualTo("PARTIAL_TECHNICAL_STOP");
        assertThat(firstCalls).containsExactly(CausalBenchmarkFinalPathReviewExecutor.Role.LUNA);

        var resumedCalls = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Role>();
        var resumed = executor(
                        (role, dossier, prior) -> {
                            resumedCalls.add(role);
                            return response(role, accept(role));
                        },
                        CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                        journal,
                        true)
                .execute(executorFrom(journal).prepareFromJournal());

        assertThat(resumed.execution()).isEqualTo("COMPLETED");
        assertThat(resumedCalls).containsExactly(CausalBenchmarkFinalPathReviewExecutor.Role.TERRA);
        assertThat(resumed.calls()).hasSize(2);
    }

    @Test
    void resumeAfterParsedLunaDecisionOnlyPaysForTerra() {
        var journal = new InterruptingJournal(report -> decisionCount(report) == 1 && providerCallCount(report) == 1);
        var firstCalls = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Role>();
        var first = executor(
                (role, dossier, prior) -> {
                    firstCalls.add(role);
                    return response(role, accept(role));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                true);

        first.execute(batch());

        var resumedCalls = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Role>();
        var resumedExecutor = executor(
                (role, dossier, prior) -> {
                    resumedCalls.add(role);
                    return response(role, accept(role));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                true);
        var prepared = resumedExecutor.prepareFromJournal();
        var resumed = resumedExecutor.execute(prepared);

        assertThat(prepared.maximumRemainingCalls()).isEqualTo(3);
        assertThat(resumed.execution()).isEqualTo("COMPLETED");
        assertThat(resumedCalls).containsExactly(CausalBenchmarkFinalPathReviewExecutor.Role.TERRA);
    }

    @Test
    void conflictReservesSolAndItsPossibleSingleCitationRepair() {
        var journal = new InterruptingJournal(report -> decisionCount(report) == 2);
        executor(
                        (role, dossier, prior) -> response(
                                role,
                                role == CausalBenchmarkFinalPathReviewExecutor.Role.TERRA
                                        ? reject(role)
                                        : accept(role)),
                        CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                        journal,
                        true)
                .execute(batch());
        var restored = executorFrom(journal).prepareFromJournal();

        assertThat(restored.maximumRemainingCalls()).isEqualTo(2);
    }

    @Test
    void unknownProviderOutcomeIsNeverAutomaticallyPaidAgain() {
        var journal = new RecordingJournal();
        var firstCalls = new AtomicInteger();
        var first = executor(
                (role, dossier, prior) -> {
                    firstCalls.incrementAndGet();
                    throw new CausalBenchmarkFinalPathReviewExecutor.ReviewHalted("SIMULATED_CONNECTION_LOSS");
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                true);
        first.execute(batch());

        var resumedCalls = new AtomicInteger();
        var resumed = executor(
                        (role, dossier, prior) -> {
                            resumedCalls.incrementAndGet();
                            return response(role, accept(role));
                        },
                        CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                        journal,
                        true)
                .execute(executorFrom(journal).prepareFromJournal());

        assertThat(firstCalls).hasValue(1);
        assertThat(resumedCalls).hasValue(0);
        assertThat(resumed.stopReason()).isEqualTo("FINAL_PATH_PROVIDER_OUTCOME_UNKNOWN");
        assertThat(resumed.calls()).isEmpty();
    }

    @Test
    void checkpointForAnotherPathPlanIsRejectedBeforeAnyProviderCall() {
        var journal = new RecordingJournal();
        executor(
                        (role, dossier, prior) -> response(role, accept(role)),
                        CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                        journal,
                        true)
                .prepare(batch());
        var changed = new CausalBenchmarkFinalPathAudit.ReviewBatch(List.of(new CausalBenchmarkFinalPathAudit.ReviewLeg(
                SOURCE, TARGET, "changed-reference", "DISCOVERY", "SELECTED:IMPACT_EXPOSURE", List.of("I01"))));
        var calls = new AtomicInteger();
        var resumed = executor(
                (role, dossier, prior) -> {
                    calls.incrementAndGet();
                    return response(role, accept(role));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                true);

        assertThatThrownBy(() -> resumed.prepare(changed))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("fingerprint");
        assertThat(calls).hasValue(0);
    }

    @Test
    void fileCheckpointWithIntentionalNullsCanBeLoadedAfterProcessRestart(@TempDir Path directory) {
        var mapper = JsonMapper.builder().build();
        var journal =
                new CausalBenchmarkFinalPathReviewExecutor.FileJournal(directory.resolve("final-path.json"), mapper);
        new CausalBenchmarkFinalPathReviewExecutor(
                        ignored -> dossier(),
                        (role, dossier, prior) -> response(role, accept(role)),
                        CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                        journal,
                        mapper,
                        true)
                .prepare(batch());

        var restored = new CausalBenchmarkFinalPathReviewExecutor(
                        ignored -> {
                            throw new AssertionError("dossier must be restored from the checkpoint");
                        },
                        (role, dossier, prior) -> {
                            throw new AssertionError("preparation must not call the provider");
                        },
                        CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                        journal,
                        mapper,
                        true)
                .prepareFromJournal();

        assertThat(restored.maximumRemainingCalls()).isEqualTo(4);
        assertThat(restored.results()).singleElement().satisfies(row -> {
            assertThat(row.dossier()).isNotNull();
            assertThat(row.finalDecision()).isNull();
            assertThat(row.pendingRole()).isNull();
        });
    }

    @Test
    void legacyV2CheckpointIsReadAndUpgradedWithoutAProviderCall() {
        var journal = new RecordingJournal();
        executor(
                        (role, dossier, prior) -> response(role, accept(role)),
                        CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                        journal,
                        true)
                .prepare(batch());
        var legacy = new LinkedHashMap<>(journal.load());
        legacy.put("contract", "final-path-leg-review-v2");
        var legacyRows = new ArrayList<Map<String, Object>>();
        for (var raw : (List<?>) legacy.get("results")) {
            var row = new LinkedHashMap<String, Object>();
            ((Map<?, ?>) raw).forEach((key, value) -> row.put(String.valueOf(key), value));
            row.remove("pendingEvidenceRepair");
            legacyRows.add(row);
        }
        legacy.put("results", legacyRows);
        journal.reports.add(legacy);
        var calls = new AtomicInteger();
        var resumed = executor(
                (role, dossier, prior) -> {
                    calls.incrementAndGet();
                    return response(role, accept(role));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                true);

        var prepared = resumed.prepareFromJournal();

        assertThat(calls).hasValue(0);
        assertThat(prepared.maximumRemainingCalls()).isEqualTo(4);
        assertThat(journal.load()).containsEntry("contract", CausalBenchmarkFinalPathReviewExecutor.CONTRACT);
    }

    @Test
    void citationTypoIsRepairedOnceWithoutChangingTheTerraDecisionOrCallingSol() {
        var decisionRoles = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Role>();
        var repairRoles = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Role>();
        var reviewer = new CausalBenchmarkFinalPathReviewExecutor.RoleReviewer() {
            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse review(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    List<CausalBenchmarkFinalPathReviewExecutor.Decision> priorDecisions) {
                decisionRoles.add(role);
                var body = role == CausalBenchmarkFinalPathReviewExecutor.Role.TERRA
                        ? rejectWithEvidence(role, SOURCE_EVIDENCE, TARGET_EVIDENCE.replace("0002", "0004"))
                        : reject(role);
                return response(role, body);
            }

            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse repairEvidence(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    CausalBenchmarkFinalPathReviewExecutor.Decision originalDecision,
                    List<String> invalidEvidenceIds) {
                repairRoles.add(role);
                assertThat(originalDecision.outcome()).isEqualTo("REJECT");
                assertThat(originalDecision.rationale()).isEqualTo("The supplied facts do not support this direction.");
                return response(
                        role, repair(originalDecision.callId(), invalidEvidenceIds.getFirst(), TARGET_EVIDENCE));
            }
        };

        var result = executor(
                        reviewer,
                        CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                        CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                        true)
                .execute(batch());

        assertThat(result.execution()).isEqualTo("COMPLETED");
        assertThat(decisionRoles)
                .containsExactly(
                        CausalBenchmarkFinalPathReviewExecutor.Role.LUNA,
                        CausalBenchmarkFinalPathReviewExecutor.Role.TERRA);
        assertThat(repairRoles).containsExactly(CausalBenchmarkFinalPathReviewExecutor.Role.TERRA);
        assertThat(result.calls())
                .extracting(CausalBenchmarkFinalPathReviewExecutor.ProviderCall::kind)
                .containsExactly(
                        CausalBenchmarkFinalPathReviewExecutor.CallKind.DECISION,
                        CausalBenchmarkFinalPathReviewExecutor.CallKind.DECISION,
                        CausalBenchmarkFinalPathReviewExecutor.CallKind.EVIDENCE_REPAIR);
        assertThat(result.calls().getLast().repairsCallId())
                .isEqualTo(result.calls().get(1).callId());
        assertThat(result.results()).singleElement().satisfies(row -> {
            assertThat(row.finalDecision().outcome()).isEqualTo("REJECT");
            assertThat(row.finalDecision().rationale())
                    .contains("Terra rationale:")
                    .contains("do not support this direction");
            assertThat(row.decisions())
                    .filteredOn(decision -> decision.role() == CausalBenchmarkFinalPathReviewExecutor.Role.TERRA)
                    .singleElement()
                    .satisfies(decision -> {
                        assertThat(decision.outcome()).isEqualTo("REJECT");
                        assertThat(decision.reasonCodes()).containsExactly("ALTERNATIVE_CAUSE");
                        assertThat(decision.evidenceIds()).containsExactly(SOURCE_EVIDENCE, TARGET_EVIDENCE);
                    });
        });
        assertThat(result.report()).containsEntry("evidenceRepairCallCount", 1L);
    }

    @Test
    void evidenceRepairCannotSmuggleAChangedSemanticVerdict() {
        var reviewer = new CausalBenchmarkFinalPathReviewExecutor.RoleReviewer() {
            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse review(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    List<CausalBenchmarkFinalPathReviewExecutor.Decision> priorDecisions) {
                return response(role, rejectWithEvidence(role, SOURCE_EVIDENCE, "outside-dossier"));
            }

            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse repairEvidence(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    CausalBenchmarkFinalPathReviewExecutor.Decision originalDecision,
                    List<String> invalidEvidenceIds) {
                return response(
                        role, """
                        {"originalCallId":"%s","outcome":"ACCEPT",
                         "replacements":[{"invalid":"%s","corrected":"%s"}]}
                        """.formatted(originalDecision.callId(), invalidEvidenceIds.getFirst(), TARGET_EVIDENCE));
            }
        };

        var result = executor(
                        reviewer,
                        CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                        CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                        true)
                .execute(batch());

        assertThat(result.execution()).isEqualTo("COMPLETED");
        assertThat(result.calls()).hasSize(2);
        assertThat(result.reviewedLegs())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathAudit.ReviewedLeg::state)
                .isEqualTo(CausalBenchmarkFinalPathAudit.LegState.UNRESOLVED);
        assertThat(result.results()).singleElement().satisfies(row -> {
            assertThat(row.finalDecision().outcome()).isEqualTo("DEFER");
            assertThat(row.failure()).contains("may contain only originalCallId and replacements");
        });
    }

    @Test
    void onlyOneEvidenceRepairIsAllowedPerLeg() {
        var repairCalls = new AtomicInteger();
        var reviewer = new CausalBenchmarkFinalPathReviewExecutor.RoleReviewer() {
            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse review(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    List<CausalBenchmarkFinalPathReviewExecutor.Decision> priorDecisions) {
                return response(
                        role,
                        rejectWithEvidence(
                                role,
                                SOURCE_EVIDENCE,
                                role == CausalBenchmarkFinalPathReviewExecutor.Role.LUNA
                                        ? "outside-luna"
                                        : "outside-terra"));
            }

            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse repairEvidence(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    CausalBenchmarkFinalPathReviewExecutor.Decision originalDecision,
                    List<String> invalidEvidenceIds) {
                repairCalls.incrementAndGet();
                return response(
                        role, repair(originalDecision.callId(), invalidEvidenceIds.getFirst(), TARGET_EVIDENCE));
            }
        };

        var result = executor(
                        reviewer,
                        CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                        CausalBenchmarkFinalPathReviewExecutor.Journal.none(),
                        true)
                .execute(batch());

        assertThat(repairCalls).hasValue(1);
        assertThat(result.calls()).hasSize(3);
        assertThat(result.calls())
                .filteredOn(call -> call.kind() == CausalBenchmarkFinalPathReviewExecutor.CallKind.EVIDENCE_REPAIR)
                .hasSize(1);
        assertThat(result.reviewedLegs())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathAudit.ReviewedLeg::state)
                .isEqualTo(CausalBenchmarkFinalPathAudit.LegState.UNRESOLVED);
    }

    @Test
    void savedEvidenceRepairIsAppliedAfterRestartWithoutPayingForItAgain() {
        var journal = new InterruptingJournal(
                report -> providerCallCount(report) == 2 && repairCallCount(report) == 1 && decisionCount(report) == 0);
        var firstRepairCalls = new AtomicInteger();
        var firstReviewer = new CausalBenchmarkFinalPathReviewExecutor.RoleReviewer() {
            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse review(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    List<CausalBenchmarkFinalPathReviewExecutor.Decision> priorDecisions) {
                return response(role, rejectWithEvidence(role, SOURCE_EVIDENCE, "outside-dossier"));
            }

            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse repairEvidence(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    CausalBenchmarkFinalPathReviewExecutor.Decision originalDecision,
                    List<String> invalidEvidenceIds) {
                firstRepairCalls.incrementAndGet();
                return response(
                        role, repair(originalDecision.callId(), invalidEvidenceIds.getFirst(), TARGET_EVIDENCE));
            }
        };
        executor(firstReviewer, CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(), journal, true)
                .execute(batch());

        var resumedDecisionRoles = new ArrayList<CausalBenchmarkFinalPathReviewExecutor.Role>();
        var resumedRepairCalls = new AtomicInteger();
        var resumedReviewer = new CausalBenchmarkFinalPathReviewExecutor.RoleReviewer() {
            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse review(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    List<CausalBenchmarkFinalPathReviewExecutor.Decision> priorDecisions) {
                resumedDecisionRoles.add(role);
                return response(role, reject(role));
            }

            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse repairEvidence(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    CausalBenchmarkFinalPathReviewExecutor.Decision originalDecision,
                    List<String> invalidEvidenceIds) {
                resumedRepairCalls.incrementAndGet();
                throw new AssertionError("saved evidence repair must be reused");
            }
        };
        var resumedExecutor =
                executor(resumedReviewer, CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(), journal, true);

        var resumed = resumedExecutor.execute(resumedExecutor.prepareFromJournal());

        assertThat(firstRepairCalls).hasValue(1);
        assertThat(resumedRepairCalls).hasValue(0);
        assertThat(resumedDecisionRoles).containsExactly(CausalBenchmarkFinalPathReviewExecutor.Role.TERRA);
        assertThat(resumed.execution()).isEqualTo("COMPLETED");
        assertThat(resumed.calls()).hasSize(3);
        assertThat(resumed.calls())
                .filteredOn(call -> call.kind() == CausalBenchmarkFinalPathReviewExecutor.CallKind.EVIDENCE_REPAIR)
                .hasSize(1);
    }

    @Test
    void unknownEvidenceRepairOutcomeIsNeverAutomaticallyPaidAgain() {
        var journal = new RecordingJournal();
        var firstReviewer = new CausalBenchmarkFinalPathReviewExecutor.RoleReviewer() {
            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse review(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    List<CausalBenchmarkFinalPathReviewExecutor.Decision> priorDecisions) {
                return response(role, rejectWithEvidence(role, SOURCE_EVIDENCE, "outside-dossier"));
            }

            @Override
            public CausalBenchmarkFinalPathReviewExecutor.ModelResponse repairEvidence(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathReviewExecutor.Dossier dossier,
                    CausalBenchmarkFinalPathReviewExecutor.Decision originalDecision,
                    List<String> invalidEvidenceIds) {
                throw new CausalBenchmarkFinalPathReviewExecutor.ReviewHalted("SIMULATED_REPAIR_CONNECTION_LOSS");
            }
        };
        executor(firstReviewer, CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(), journal, true)
                .execute(batch());

        var resumedCalls = new AtomicInteger();
        var resumed = executor(
                (role, dossier, prior) -> {
                    resumedCalls.incrementAndGet();
                    return response(role, reject(role));
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                true);
        var result = resumed.execute(resumed.prepareFromJournal());

        assertThat(resumedCalls).hasValue(0);
        assertThat(result.execution()).isEqualTo("PARTIAL_TECHNICAL_STOP");
        assertThat(result.stopReason()).isEqualTo("FINAL_PATH_PROVIDER_OUTCOME_UNKNOWN");
        assertThat(result.calls()).hasSize(1);
        assertThat(result.results())
                .singleElement()
                .extracting(CausalBenchmarkFinalPathReviewExecutor.LegResult::pendingEvidenceRepair)
                .isEqualTo(true);
    }

    private static CausalBenchmarkFinalPathReviewExecutor executor(
            CausalBenchmarkFinalPathReviewExecutor.RoleReviewer reviewer,
            CausalBenchmarkFinalPathReviewExecutor.DispatchGate gate,
            CausalBenchmarkFinalPathReviewExecutor.Journal journal,
            boolean usageRequired) {
        return new CausalBenchmarkFinalPathReviewExecutor(
                ignored -> dossier(),
                reviewer,
                gate,
                journal,
                JsonMapper.builder().build(),
                usageRequired);
    }

    private static CausalBenchmarkFinalPathReviewExecutor executorFrom(
            CausalBenchmarkFinalPathReviewExecutor.Journal journal) {
        return executor(
                (role, dossier, prior) -> {
                    throw new AssertionError("unexpected provider call while restoring checkpoint");
                },
                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                journal,
                true);
    }

    private static int providerCallCount(Map<String, Object> report) {
        return report.get("providerCalls") instanceof List<?> calls ? calls.size() : 0;
    }

    private static int decisionCount(Map<String, Object> report) {
        if (!(report.get("results") instanceof List<?> results) || results.isEmpty()) return 0;
        var row = (Map<?, ?>) results.getFirst();
        return row.get("decisions") instanceof List<?> decisions ? decisions.size() : 0;
    }

    private static int repairCallCount(Map<String, Object> report) {
        if (!(report.get("providerCalls") instanceof List<?> calls)) return 0;
        return (int) calls.stream()
                .filter(item -> item instanceof Map<?, ?> call && "EVIDENCE_REPAIR".equals(call.get("callKind")))
                .count();
    }

    private static CausalBenchmarkFinalPathAudit.ReviewBatch batch() {
        return new CausalBenchmarkFinalPathAudit.ReviewBatch(List.of(new CausalBenchmarkFinalPathAudit.ReviewLeg(
                SOURCE, TARGET, "discovery-1", "DISCOVERY", "SELECTED:IMPACT_EXPOSURE", List.of("I01", "I02"))));
    }

    private static CausalBenchmarkFinalPathReviewExecutor.Dossier dossier() {
        var leg = batch().legs().getFirst();
        var source = new CausalBenchmarkFinalPathReviewExecutor.EventSnapshot(
                SOURCE,
                "DISASTER",
                "2026-11-02T00:00:00Z",
                "2026-11-03T00:00:00Z",
                List.of(new CausalBenchmarkFinalPathReviewExecutor.Evidence(
                        SOURCE_EVIDENCE,
                        SOURCE,
                        "Publisher A",
                        "2026-11-02T12:00:00Z",
                        "A tsunami damaged Tokyo freight terminals.")));
        var target = new CausalBenchmarkFinalPathReviewExecutor.EventSnapshot(
                TARGET,
                "SUPPLY_RESTRICTION",
                "2026-11-03T00:00:00Z",
                "2026-11-04T00:00:00Z",
                List.of(new CausalBenchmarkFinalPathReviewExecutor.Evidence(
                        TARGET_EVIDENCE,
                        TARGET,
                        "Publisher B",
                        "2026-11-03T12:00:00Z",
                        "Construction material deliveries fell sharply.")));
        return new CausalBenchmarkFinalPathReviewExecutor.Dossier(
                leg, source, target, Map.of("origin", "IMPACT_EXPOSURE", "rank", 1));
    }

    private CausalBenchmarkFinalPathReviewExecutor.Dossier dossierFor(CausalBenchmarkFinalPathAudit.ReviewLeg leg) {
        var sourceEvidence = "source-" + leg.causeEventId();
        var targetEvidence = "target-" + leg.effectEventId();
        var source = new CausalBenchmarkFinalPathReviewExecutor.EventSnapshot(
                leg.causeEventId(),
                "DISASTER",
                "2026-11-02T00:00:00Z",
                "2026-11-03T00:00:00Z",
                List.of(new CausalBenchmarkFinalPathReviewExecutor.Evidence(
                        sourceEvidence,
                        leg.causeEventId(),
                        "Publisher A",
                        "2026-11-02T12:00:00Z",
                        "A source event occurred.")));
        var target = new CausalBenchmarkFinalPathReviewExecutor.EventSnapshot(
                leg.effectEventId(),
                "SUPPLY_RESTRICTION",
                "2026-11-03T00:00:00Z",
                "2026-11-04T00:00:00Z",
                List.of(new CausalBenchmarkFinalPathReviewExecutor.Evidence(
                        targetEvidence,
                        leg.effectEventId(),
                        "Publisher B",
                        "2026-11-03T12:00:00Z",
                        "A target event followed.")));
        return new CausalBenchmarkFinalPathReviewExecutor.Dossier(
                leg, source, target, Map.of("origin", "SEARCH", "rank", 1));
    }

    private static CausalBenchmarkFinalPathReviewExecutor.ModelResponse response(
            CausalBenchmarkFinalPathReviewExecutor.Role role, String body) {
        return new CausalBenchmarkFinalPathReviewExecutor.ModelResponse(
                UUID.randomUUID().toString(),
                "scripted",
                "scripted-" + role.name().toLowerCase(),
                body,
                100L,
                25L,
                0L);
    }

    private static String accept(CausalBenchmarkFinalPathReviewExecutor.Role role) {
        return """
                {"role":"%s","outcome":"ACCEPT","relationType":"CONTRIBUTES_TO",
                 "evidenceLevel":"SUPPORTED","confidence":0.82,"reasonCodes":["CASE_MECHANISM"],
                 "evidenceIds":["%s","%s"],"rationale":"The ordered case facts support this leg.",
                 "structuredAssessment":%s}
                """.formatted(role, SOURCE_EVIDENCE, TARGET_EVIDENCE, acceptedAssessment());
    }

    private static String accept(
            CausalBenchmarkFinalPathReviewExecutor.Role role, CausalBenchmarkFinalPathReviewExecutor.Dossier dossier) {
        return """
                {"role":"%s","outcome":"ACCEPT","relationType":"CONTRIBUTES_TO",
                 "evidenceLevel":"SUPPORTED","confidence":0.82,"reasonCodes":["CASE_MECHANISM"],
                 "evidenceIds":["%s","%s"],"rationale":"The ordered case facts support this leg.",
                 "structuredAssessment":%s}
                """.formatted(
                        role,
                        dossier.sourceEvidenceIds().iterator().next(),
                        dossier.targetEvidenceIds().iterator().next(),
                        acceptedAssessment());
    }

    private static String reject(CausalBenchmarkFinalPathReviewExecutor.Role role) {
        return rejectWithEvidence(role, SOURCE_EVIDENCE, TARGET_EVIDENCE);
    }

    private static String rejectWithEvidence(
            CausalBenchmarkFinalPathReviewExecutor.Role role, String sourceEvidence, String targetEvidence) {
        return """
                {"role":"%s","outcome":"REJECT","relationType":null,
                 "evidenceLevel":"HYPOTHESIZED","confidence":0.74,"reasonCodes":["ALTERNATIVE_CAUSE"],
                 "evidenceIds":["%s","%s"],"rationale":"The supplied facts do not support this direction.",
                 "structuredAssessment":%s}
                """.formatted(role, sourceEvidence, targetEvidence, rejectedAssessment());
    }

    private static String acceptedAssessment() {
        return """
                {"sourceGrounding":"SUPPORTED","targetGrounding":"SUPPORTED",
                 "temporalOrder":"SUPPORTED","concreteMechanism":"SUPPORTED",
                 "carrierContinuity":"SUPPORTED","contradiction":"ABSENT",
                 "materialAlternative":"ABSENT","contradictionEvidenceIds":[],
                 "materialAlternativeEvidenceIds":[]}
                """.strip();
    }

    private static String rejectedAssessment() {
        return """
                {"sourceGrounding":"SUPPORTED","targetGrounding":"SUPPORTED",
                 "temporalOrder":"SUPPORTED","concreteMechanism":"CONTRADICTED",
                 "carrierContinuity":"UNKNOWN","contradiction":"UNKNOWN",
                 "materialAlternative":"UNKNOWN","contradictionEvidenceIds":[],
                 "materialAlternativeEvidenceIds":[]}
                """.strip();
    }

    private static String repair(String originalCallId, String invalidEvidence, String correctedEvidence) {
        return """
                {"originalCallId":"%s","replacements":[{"invalid":"%s","corrected":"%s"}]}
                """.formatted(originalCallId, invalidEvidence, correctedEvidence);
    }

    private static final class RecordingJournal implements CausalBenchmarkFinalPathReviewExecutor.Journal {
        private final List<Map<String, Object>> reports = new ArrayList<>();

        @Override
        public void save(Map<String, Object> report) {
            reports.add(new LinkedHashMap<>(report));
        }

        @Override
        public Map<String, Object> load() {
            return reports.isEmpty() ? Map.of() : reports.getLast();
        }
    }

    private static final class InterruptingJournal implements CausalBenchmarkFinalPathReviewExecutor.Journal {
        private final Predicate<Map<String, Object>> interruptAt;
        private Map<String, Object> checkpoint = Map.of();
        private boolean interrupted;

        private InterruptingJournal(Predicate<Map<String, Object>> interruptAt) {
            this.interruptAt = interruptAt;
        }

        @Override
        public void save(Map<String, Object> report) {
            checkpoint = new LinkedHashMap<>(report);
            if (!interrupted && interruptAt.test(report)) {
                interrupted = true;
                throw new CausalBenchmarkFinalPathReviewExecutor.ReviewHalted("SIMULATED_PROCESS_STOP");
            }
        }

        @Override
        public Map<String, Object> load() {
            return checkpoint;
        }
    }
}
