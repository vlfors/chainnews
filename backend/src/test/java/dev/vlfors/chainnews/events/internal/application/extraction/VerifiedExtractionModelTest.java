package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventMentionTestFixtures.verifiedMention;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class VerifiedExtractionModelTest {

    private static final UUID ARTICLE_ID = UUID.fromString("10000000-0000-0000-0000-000000000099");
    private static final String CONTENT_HASH = "a".repeat(64);

    @Test
    void evidenceOffsetsMustCoverExactlyTheStoredText() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new EvidenceReference(ARTICLE_ID, CONTENT_HASH, 0, 20, "Acme acquired Beta"))
                .withMessage("text length must match the referenced offset range");
    }

    @Test
    void extractionResultRejectsAMentionFromAnotherArticleSnapshot() {
        var otherArticleMention = verifiedMention(
                EventModality.OCCURRED, UUID.fromString("10000000-0000-0000-0000-000000000098"), "b".repeat(64));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ExtractionResult(
                        ARTICLE_ID,
                        CONTENT_HASH,
                        "segmenter-v1",
                        "extractor-v1",
                        "prompt-v1",
                        "schema-v1",
                        "model-v1",
                        List.of(),
                        List.of(otherArticleMention),
                        RequiredRoleRepairDiagnostics.notRequired("repair-v1")))
                .withMessage("mention must reference the result article snapshot");
    }

    @Test
    void verifiedFieldsMustOccurInTheirEvidence() {
        var evidence = new EvidenceReference(ARTICLE_ID, CONTENT_HASH, 0, 18, "Acme acquired Beta");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> new EventTrigger("purchased", evidence))
                .withMessage("text must occur verbatim in evidence");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new EventArgument(EventArgumentRole.BUYER, "Gamma", evidence))
                .withMessage("value must occur verbatim in evidence");
    }
}
