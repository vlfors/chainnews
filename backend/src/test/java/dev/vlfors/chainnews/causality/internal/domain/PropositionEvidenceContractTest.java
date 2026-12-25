package dev.vlfors.chainnews.causality.internal.domain;

import dev.vlfors.chainnews.events.relationclaims.EventRelationClaimLinkChanged;
import dev.vlfors.chainnews.events.relationclaims.EventRelationPropositionLinkChanged;
import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointReference;
import dev.vlfors.chainnews.events.causalendpoints.OpenCausalPropositionChanged;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PropositionEvidenceContractTest {
    @Test
    void aLegacyClaimFingerprintDoesNotChangeWhenPropositionFieldsAreAbsent() {
        var claimId = UUID.fromString("10000000-0000-0000-0000-000000000001");
        var cause = UUID.fromString("10000000-0000-0000-0000-000000000002");
        var effect = UUID.fromString("10000000-0000-0000-0000-000000000003");
        var legacy = claim(claimId, cause, effect, 1, null, null, "EXPLICIT", "after");
        var same = claim(claimId, cause, effect, 1, null, null, "EXPLICIT", "after");

        assertThat(legacy.canonical()).isEqualTo(same.canonical());
        assertThat(legacy.canonical()).doesNotContain("proposition");
        assertThat(legacy.decidesEvidenceLevel()).isFalse();
    }

    @Test
    void aPropositionAppendsItsOwnFieldsAndStillDoesNotChooseAnEvidenceLevel() {
        var proposition =
                claim(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 2, true, "SUPPORTS", "PROPOSITION", "");

        assertThat(proposition.canonical()).contains("|proposition|true|SUPPORTS|2");
        assertThat(proposition.decidesEvidenceLevel()).isFalse();
        assertThat(proposition.kind()).isNotEqualTo("EXPLICIT");
    }

    @Test
    void propositionMessagesUseSchemaTwoAndClaimMessagesStayOnSchemaOne() {
        var cause = UUID.randomUUID();
        var effect = UUID.randomUUID();
        var proposition = new EventRelationPropositionLinkChanged(
                UUID.randomUUID(),
                UUID.randomUUID(),
                cause,
                effect,
                1,
                EventRelationPropositionLinkChanged.Status.ACTIVE,
                List.of(UUID.randomUUID()),
                1,
                "fingerprint",
                UUID.randomUUID(),
                UUID.randomUUID(),
                Instant.parse("2026-10-01T00:00:00Z"),
                EventRelationPropositionLinkChanged.CURRENT_SCHEMA_VERSION);

        assertThat(proposition.schemaVersion()).isEqualTo(2);
        assertThat(EventRelationPropositionLinkChanged.TOPIC).isEqualTo("event-relation-proposition.changed.v2");
        assertThatThrownBy(() -> new EventRelationClaimLinkChanged(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        cause,
                        effect,
                        1,
                        EventRelationClaimLinkChanged.Status.ACTIVE,
                        List.of(UUID.randomUUID()),
                        "EXPLICIT",
                        1,
                        "fingerprint",
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        Instant.parse("2026-10-01T00:00:00Z"),
                        2))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void promotedOpenPropositionKeepsTheBindingActiveWithTwoEventEndpoints() {
        var sourceMention = UUID.randomUUID();
        var targetMention = UUID.randomUUID();
        var source = new CausalEndpointReference(
                sourceMention,
                CausalEndpointReference.Kind.EVENT,
                List.of(sourceMention),
                UUID.randomUUID(),
                2,
                "a".repeat(64));
        var target = new CausalEndpointReference(
                targetMention,
                CausalEndpointReference.Kind.EVENT,
                List.of(targetMention),
                UUID.randomUUID(),
                2,
                "b".repeat(64));
        var promoted = new OpenCausalPropositionChanged(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "PROMOTED",
                source,
                target,
                List.of(),
                "c".repeat(64),
                2,
                UUID.randomUUID(),
                UUID.randomUUID(),
                Instant.parse("2026-11-18T00:00:00Z"),
                OpenCausalPropositionChanged.CURRENT_SCHEMA_VERSION);

        assertThat(promoted.active()).isTrue();
        assertThatThrownBy(() -> new OpenCausalPropositionChanged(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "PROMOTED",
                        source,
                        new CausalEndpointReference(
                                targetMention,
                                CausalEndpointReference.Kind.MENTION,
                                List.of(targetMention),
                                null,
                                2,
                                "b".repeat(64)),
                        List.of(),
                        "c".repeat(64),
                        2,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        Instant.parse("2026-11-18T00:00:00Z"),
                        OpenCausalPropositionChanged.CURRENT_SCHEMA_VERSION))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void bothPendingOpenPropositionKeepsTwoMentionEndpointsActive() {
        var sourceMention = UUID.randomUUID();
        var targetMention = UUID.randomUUID();
        var source = new CausalEndpointReference(
                sourceMention, CausalEndpointReference.Kind.MENTION, List.of(sourceMention), null, 1, "a".repeat(64));
        var target = new CausalEndpointReference(
                targetMention, CausalEndpointReference.Kind.MENTION, List.of(targetMention), null, 1, "b".repeat(64));

        var pending = new OpenCausalPropositionChanged(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "PENDING_BOTH_BINDING",
                source,
                target,
                List.of(),
                "c".repeat(64),
                1,
                UUID.randomUUID(),
                UUID.randomUUID(),
                Instant.parse("2026-11-21T00:00:00Z"),
                OpenCausalPropositionChanged.CURRENT_SCHEMA_VERSION);

        assertThat(pending.active()).isTrue();
        assertThatThrownBy(() -> new OpenCausalPropositionChanged(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "PENDING_BOTH_BINDING",
                        source,
                        new CausalEndpointReference(
                                targetMention,
                                CausalEndpointReference.Kind.EVENT,
                                List.of(targetMention),
                                UUID.randomUUID(),
                                1,
                                "b".repeat(64)),
                        List.of(),
                        "c".repeat(64),
                        1,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        Instant.parse("2026-11-21T00:00:00Z"),
                        OpenCausalPropositionChanged.CURRENT_SCHEMA_VERSION))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static EvidenceItem.Claim claim(
            UUID claimId,
            UUID cause,
            UUID effect,
            int version,
            Boolean presents,
            String polarity,
            String kind,
            String cue) {
        return new EvidenceItem.Claim(
                claimId, cause, effect, kind, cue, "AUTHOR", null, false, null, version, presents, polarity);
    }
}
