package dev.vlfors.chainnews.causality.analysisresults;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CausalOpenEndpointContractTest {

    @Test
    void equivalentMentionToEventPromotionKeepsMaterialIdentityAndPaidWorkKey() {
        var sourceMention = endpoint(1, CausalEndpointSnapshot.Kind.MENTION, null, fp("outflow-meaning"));
        var sourceEvent = endpoint(9, CausalEndpointSnapshot.Kind.EVENT, id(101), fp("outflow-meaning"));
        var target = endpoint(2, CausalEndpointSnapshot.Kind.EVENT, id(102), fp("decline-meaning"));
        var proposition = proposition(
                CausalPropositionSnapshot.Polarity.POSITIVE, CausalPropositionSnapshot.Modality.OCCURRED, List.of());
        var before = hypothesis(sourceMention, target, proposition, "CLAIM", Set.of("CLAIM"));
        var after = hypothesis(sourceEvent, target, proposition, "CLAIM", Set.of("CLAIM", "EMBEDDING"));

        assertThat(sourceEvent.materialFingerprint()).isEqualTo(sourceMention.materialFingerprint());
        assertThat(after.paidWorkKey()).isEqualTo(before.paidWorkKey());
        assertThat(CausalAssessmentReusePolicy.decide(before, after))
                .isEqualTo(CausalAssessmentReusePolicy.Decision.REUSE);
    }

    @Test
    void sameTextWithDifferentBindingMeaningOrPropositionRequiresReplay() {
        var target = endpoint(2, CausalEndpointSnapshot.Kind.EVENT, id(102), fp("decline-meaning"));
        var prior = hypothesis(
                endpoint(1, CausalEndpointSnapshot.Kind.MENTION, null, fp("fund-a")),
                target,
                proposition(
                        CausalPropositionSnapshot.Polarity.POSITIVE,
                        CausalPropositionSnapshot.Modality.OCCURRED,
                        List.of()),
                "SEARCH",
                Set.of("SEARCH"));
        var rebound = hypothesis(
                endpoint(1, CausalEndpointSnapshot.Kind.EVENT, id(201), fp("fund-b")),
                target,
                prior.proposition(),
                "SEARCH",
                Set.of("SEARCH"));
        var denied = hypothesis(
                prior.source(),
                target,
                proposition(
                        CausalPropositionSnapshot.Polarity.DENIED,
                        CausalPropositionSnapshot.Modality.OCCURRED,
                        List.of()),
                "SEARCH",
                Set.of("SEARCH"));

        assertThat(CausalAssessmentReusePolicy.decide(prior, rebound))
                .isEqualTo(CausalAssessmentReusePolicy.Decision.REPLAY);
        assertThat(CausalAssessmentReusePolicy.decide(prior, denied))
                .isEqualTo(CausalAssessmentReusePolicy.Decision.REPLAY);
    }

    @Test
    void endpointMaterialityMatrixSeparatesAuditVersionsFromSemanticChanges() {
        var endpointId = id(1);
        var mentionId = id(11);
        var eventId = id(101);
        var articleId = id(500);
        var participant = new CausalEndpointSnapshot.Participant(
                "ASSET", "Ethereum ETFs", id(600), "RESOLVED", fp("ethereum-etfs"));
        var time = new CausalEndpointSnapshot.Time(
                "Monday", Instant.parse("2026-10-01T00:00:00Z"), null, "DAY", fp("2026-10-01"));
        var evidence = new CausalEndpointSnapshot.Evidence(
                articleId, "P001", "Ethereum ETFs recorded net outflows", fp("evidence"));
        var materialVersion = new CausalEndpointSnapshot.MaterialVersion("mention", 1, fp("mention-material"));
        var unresolved = CausalEndpointSnapshot.capture(
                endpointId,
                CausalEndpointSnapshot.Kind.MENTION,
                List.of(mentionId),
                null,
                1,
                fp("source-content"),
                fp("outflow-meaning"),
                "ETF_NET_OUTFLOW",
                "Ethereum ETFs recorded net outflows",
                "OCCURRED",
                List.of(participant),
                time,
                List.of(evidence),
                List.of(materialVersion));
        var auditOnlyRevision = CausalEndpointSnapshot.capture(
                endpointId,
                CausalEndpointSnapshot.Kind.MENTION,
                List.of(mentionId),
                null,
                2,
                fp("source-content"),
                fp("outflow-meaning"),
                "ETF_NET_OUTFLOW",
                "Ethereum ETFs recorded net outflows",
                "OCCURRED",
                List.of(participant),
                time,
                List.of(evidence),
                List.of(new CausalEndpointSnapshot.MaterialVersion("mention", 2, fp("mention-material"))));
        var equivalentPromotion = CausalEndpointSnapshot.capture(
                id(9),
                CausalEndpointSnapshot.Kind.EVENT,
                List.of(mentionId),
                eventId,
                2,
                fp("source-content"),
                fp("outflow-meaning"),
                "ETF_NET_OUTFLOW",
                "Ethereum ETFs recorded net outflows",
                "OCCURRED",
                List.of(participant),
                time,
                List.of(evidence),
                List.of(materialVersion));
        var materialRebinding = CausalEndpointSnapshot.capture(
                id(9),
                CausalEndpointSnapshot.Kind.EVENT,
                List.of(mentionId),
                eventId,
                2,
                fp("source-content"),
                fp("different-fund"),
                "ETF_NET_OUTFLOW",
                "Ethereum ETFs recorded net outflows",
                "OCCURRED",
                List.of(participant),
                time,
                List.of(evidence),
                List.of(materialVersion));
        var newEvidence = CausalEndpointSnapshot.capture(
                endpointId,
                CausalEndpointSnapshot.Kind.MENTION,
                List.of(mentionId),
                null,
                2,
                fp("source-content-v2"),
                fp("outflow-meaning"),
                "ETF_NET_OUTFLOW",
                "Ethereum ETFs recorded net outflows after sustained redemptions",
                "OCCURRED",
                List.of(participant),
                time,
                List.of(new CausalEndpointSnapshot.Evidence(
                        articleId, "P002", "Ethereum ETFs recorded sustained net outflows", fp("evidence-v2"))),
                List.of(new CausalEndpointSnapshot.MaterialVersion("mention", 2, fp("mention-material-v2"))));

        assertThat(auditOnlyRevision.materialFingerprint()).isEqualTo(unresolved.materialFingerprint());
        assertThat(equivalentPromotion.materialFingerprint()).isEqualTo(unresolved.materialFingerprint());
        assertThat(equivalentPromotion.snapshotFingerprint()).isNotEqualTo(unresolved.snapshotFingerprint());
        assertThat(materialRebinding.materialFingerprint()).isNotEqualTo(unresolved.materialFingerprint());
        assertThat(newEvidence.materialFingerprint()).isNotEqualTo(unresolved.materialFingerprint());
    }

    @Test
    void publicationPreservesFullPropositionAndRequiresCurrentDistinctEvents() {
        var source = endpoint(1, CausalEndpointSnapshot.Kind.EVENT, id(101), fp("source"));
        var target = endpoint(2, CausalEndpointSnapshot.Kind.EVENT, id(102), fp("target"));
        var positive = hypothesis(
                source,
                target,
                proposition(
                        CausalPropositionSnapshot.Polarity.POSITIVE,
                        CausalPropositionSnapshot.Modality.OCCURRED,
                        List.of()),
                "CLAIM",
                Set.of("CLAIM"));
        var denied = hypothesis(
                source,
                target,
                proposition(
                        CausalPropositionSnapshot.Polarity.DENIED,
                        CausalPropositionSnapshot.Modality.OCCURRED,
                        List.of()),
                "CLAIM",
                Set.of("CLAIM"));
        var conditional = hypothesis(
                source,
                target,
                proposition(
                        CausalPropositionSnapshot.Polarity.POSITIVE,
                        CausalPropositionSnapshot.Modality.CONDITIONAL,
                        List.of("if rates remain high")),
                "CLAIM",
                Set.of("CLAIM"));
        var unresolved = hypothesis(
                endpoint(3, CausalEndpointSnapshot.Kind.MENTION, null, fp("source")),
                target,
                positive.proposition(),
                "CLAIM",
                Set.of("CLAIM"));

        assertThat(CausalPublicationPolicy.decide(
                        positive,
                        CausalPublicationPolicy.Conclusion.SUPPORTED,
                        CausalPublicationPolicy.InputState.CURRENT_VALID))
                .isEqualTo(new CausalPublicationPolicy.Decision(true, "CONTRIBUTES_TO", "PUBLISHABLE"));
        assertThat(CausalPublicationPolicy.decide(
                                denied,
                                CausalPublicationPolicy.Conclusion.SUPPORTED,
                                CausalPublicationPolicy.InputState.CURRENT_VALID)
                        .reason())
                .isEqualTo("NON_POSITIVE_PROPOSITION");
        assertThat(CausalPublicationPolicy.decide(
                                conditional,
                                CausalPublicationPolicy.Conclusion.SUPPORTED,
                                CausalPublicationPolicy.InputState.CURRENT_VALID)
                        .reason())
                .isEqualTo("NON_OCCURRED_PROPOSITION");
        assertThat(CausalPublicationPolicy.decide(
                                unresolved,
                                CausalPublicationPolicy.Conclusion.SUPPORTED,
                                CausalPublicationPolicy.InputState.CURRENT_VALID)
                        .reason())
                .isEqualTo("UNRESOLVED_ENDPOINT");
        assertThat(CausalPublicationPolicy.decide(
                                positive,
                                CausalPublicationPolicy.Conclusion.SUPPORTED,
                                CausalPublicationPolicy.InputState.WRONG_BINDING)
                        .reason())
                .isEqualTo("RECONCILE_IDENTITY");
    }

    @Test
    void selfCollapsedBindingIsReconciledAndNeverPublished() {
        var eventId = id(777);
        var source = endpoint(1, CausalEndpointSnapshot.Kind.EVENT, eventId, fp("source"));
        var target = endpoint(2, CausalEndpointSnapshot.Kind.EVENT, eventId, fp("target"));
        var collapsed = hypothesis(
                source,
                target,
                proposition(
                        CausalPropositionSnapshot.Polarity.POSITIVE,
                        CausalPropositionSnapshot.Modality.OCCURRED,
                        List.of()),
                "SEARCH",
                Set.of("SEARCH"));

        assertThat(collapsed.selfCollapsed()).isTrue();
        assertThat(CausalAssessmentReusePolicy.decide(collapsed, collapsed))
                .isEqualTo(CausalAssessmentReusePolicy.Decision.RECONCILE_SELF_PAIR);
        assertThat(CausalPublicationPolicy.decide(
                                collapsed,
                                CausalPublicationPolicy.Conclusion.SUPPORTED,
                                CausalPublicationPolicy.InputState.CURRENT_VALID)
                        .publishable())
                .isFalse();
    }

    @Test
    void publicationMatrixNeverTurnsNonSupportedProspectiveOrStaleInputIntoAnOccurredEdge() {
        var source = endpoint(1, CausalEndpointSnapshot.Kind.EVENT, id(101), fp("source"));
        var target = endpoint(2, CausalEndpointSnapshot.Kind.EVENT, id(102), fp("target"));
        for (var conclusion : List.of(
                CausalPublicationPolicy.Conclusion.NOT_SUPPORTED,
                CausalPublicationPolicy.Conclusion.UNDETERMINED,
                CausalPublicationPolicy.Conclusion.CONTESTED)) {
            assertThat(CausalPublicationPolicy.decide(
                                    hypothesis(
                                            source,
                                            target,
                                            proposition(
                                                    CausalPropositionSnapshot.Polarity.POSITIVE,
                                                    CausalPropositionSnapshot.Modality.OCCURRED,
                                                    List.of()),
                                            "SEARCH",
                                            Set.of("SEARCH")),
                                    conclusion,
                                    CausalPublicationPolicy.InputState.CURRENT_VALID)
                            .publishable())
                    .isFalse();
        }
        for (var modality : List.of(
                CausalPropositionSnapshot.Modality.POSSIBLE,
                CausalPropositionSnapshot.Modality.PLANNED,
                CausalPropositionSnapshot.Modality.CONDITIONAL)) {
            assertThat(CausalPublicationPolicy.decide(
                                    hypothesis(
                                            source,
                                            target,
                                            proposition(
                                                    CausalPropositionSnapshot.Polarity.POSITIVE, modality, List.of()),
                                            "SEARCH",
                                            Set.of("SEARCH")),
                                    CausalPublicationPolicy.Conclusion.SUPPORTED,
                                    CausalPublicationPolicy.InputState.CURRENT_VALID)
                            .publishable())
                    .isFalse();
        }
        for (var state : List.of(
                CausalPublicationPolicy.InputState.STALE, CausalPublicationPolicy.InputState.TECHNICAL_BLOCKED)) {
            assertThat(CausalPublicationPolicy.decide(
                                    hypothesis(
                                            source,
                                            target,
                                            proposition(
                                                    CausalPropositionSnapshot.Polarity.POSITIVE,
                                                    CausalPropositionSnapshot.Modality.OCCURRED,
                                                    List.of()),
                                            "SEARCH",
                                            Set.of("SEARCH")),
                                    CausalPublicationPolicy.Conclusion.SUPPORTED,
                                    state)
                            .publishable())
                    .isFalse();
        }
    }

    @Test
    void causesAndContributesToRemainDifferentOperators() {
        var source = endpoint(1, CausalEndpointSnapshot.Kind.EVENT, id(101), fp("source"));
        var target = endpoint(2, CausalEndpointSnapshot.Kind.EVENT, id(102), fp("target"));
        var causes = CausalPropositionSnapshot.capture(
                CausalPropositionSnapshot.Operator.CAUSES,
                CausalPropositionSnapshot.Polarity.POSITIVE,
                CausalPropositionSnapshot.Modality.ONGOING,
                List.of(),
                "the shutdown causes the shortage");
        var result = CausalPublicationPolicy.decide(
                hypothesis(source, target, causes, "CLAIM", Set.of("CLAIM")),
                CausalPublicationPolicy.Conclusion.SUPPORTED,
                CausalPublicationPolicy.InputState.CURRENT_VALID);

        assertThat(result).isEqualTo(new CausalPublicationPolicy.Decision(true, "CAUSES", "PUBLISHABLE"));
    }

    private static CausalHypothesisSnapshot hypothesis(
            CausalEndpointSnapshot source,
            CausalEndpointSnapshot target,
            CausalPropositionSnapshot proposition,
            String origin,
            Set<String> channels) {
        return CausalHypothesisSnapshot.capture(
                id(900), 1, source, target, proposition, origin, channels, Set.of(id(901)));
    }

    private static CausalPropositionSnapshot proposition(
            CausalPropositionSnapshot.Polarity polarity,
            CausalPropositionSnapshot.Modality modality,
            List<String> conditions) {
        return CausalPropositionSnapshot.capture(
                CausalPropositionSnapshot.Operator.CONTRIBUTES_TO,
                polarity,
                modality,
                conditions,
                "ETF outflows contributed to selling pressure");
    }

    private static CausalEndpointSnapshot endpoint(
            int value, CausalEndpointSnapshot.Kind kind, UUID eventId, String bindingMeaning) {
        var articleId = id(500);
        return CausalEndpointSnapshot.capture(
                id(value),
                kind,
                List.of(id(10 + value)),
                eventId,
                value,
                fp("source-content"),
                bindingMeaning,
                "ETF_NET_OUTFLOW",
                "Ethereum ETFs recorded net outflows",
                "OCCURRED",
                List.of(new CausalEndpointSnapshot.Participant(
                        "ASSET", "Ethereum ETFs", id(600), "RESOLVED", fp("ethereum-etfs"))),
                new CausalEndpointSnapshot.Time(
                        "Monday", Instant.parse("2026-10-01T00:00:00Z"), null, "DAY", fp("2026-10-01")),
                List.of(new CausalEndpointSnapshot.Evidence(
                        articleId, "P001", "Ethereum ETFs recorded net outflows", fp("evidence"))),
                List.of(new CausalEndpointSnapshot.MaterialVersion("mention", value, fp("mention-material"))));
    }

    private static UUID id(long value) {
        return new UUID(0, value);
    }

    private static String fp(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
