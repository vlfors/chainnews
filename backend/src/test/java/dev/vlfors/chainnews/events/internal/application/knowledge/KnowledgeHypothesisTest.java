package dev.vlfors.chainnews.events.internal.application.knowledge;

import dev.vlfors.chainnews.events.knowledgehypotheses.KnowledgeHypothesis;
import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KnowledgeHypothesisTest {
    @Test
    void preservesTypedProposalAndAuthoritativeVerificationWithoutModelRationale() {
        var proposed = proposal(KnowledgeHypothesis.RelationType.LOCATED_IN);
        var queued = proposed.queue(Instant.parse("2026-11-17T10:00:01Z"));
        var verified = queued.resolve(
                KnowledgeHypothesis.Status.VERIFIED, provenance("Rotterdam"), Instant.parse("2026-11-17T10:00:02Z"));

        assertThat(verified.relationType()).isEqualTo(KnowledgeHypothesis.RelationType.LOCATED_IN);
        assertThat(verified.verification().sourceType()).isEqualTo("PORT_AUTHORITY_CATALOG");
        assertThat(verified.verification().contentFingerprint()).hasSize(64);
        assertThat(KnowledgeHypothesis.class.getRecordComponents())
                .extracting(RecordComponent::getName)
                .doesNotContain("rationale");
    }

    @Test
    void correctionAppendsNewProposalMaterialAndCannotRewriteHistoryInPlace() {
        var verified = proposal(KnowledgeHypothesis.RelationType.OPERATED_BY)
                .queue(Instant.parse("2026-11-17T10:00:01Z"))
                .resolve(KnowledgeHypothesis.Status.REFUTED, provenance(null), Instant.parse("2026-11-17T10:00:02Z"));
        var corrected = verified.correct(
                "Correct operator",
                null,
                "c".repeat(64),
                "verify operator registry",
                Instant.parse("2026-11-17T10:00:03Z"));

        assertThat(corrected.version()).isEqualTo(verified.version() + 1);
        assertThat(corrected.status()).isEqualTo(KnowledgeHypothesis.Status.PROPOSED);
        assertThat(corrected.materialFingerprint()).isNotEqualTo(verified.materialFingerprint());
        assertThatThrownBy(() -> corrected.correct("another", null, "d".repeat(64), "hint", Instant.now()))
                .isInstanceOf(IllegalStateException.class);
    }

    private static KnowledgeHypothesis proposal(KnowledgeHypothesis.RelationType relation) {
        return KnowledgeHypothesis.proposed(
                UUID.randomUUID(),
                KnowledgeHypothesis.SubjectKind.ENTITY,
                UUID.randomUUID(),
                "Port Alpha",
                relation,
                "Rotterdam",
                null,
                KnowledgeHypothesis.Origin.MODEL_SUGGESTED,
                "test-model",
                "knowledge-v1",
                "a".repeat(64),
                "verify against the port authority catalog",
                Instant.parse("2026-11-17T10:00:00Z"));
    }

    static KnowledgeHypothesis.Verification provenance(String matched) {
        return new KnowledgeHypothesis.Verification(
                "PORT_AUTHORITY_CATALOG",
                "port-record-42",
                "https://catalog.invalid/ports/42",
                "b".repeat(64),
                Instant.parse("2026-11-17T09:00:00Z"),
                null,
                null,
                matched,
                null);
    }
}
