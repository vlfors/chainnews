package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegment;
import dev.vlfors.chainnews.events.internal.application.extraction.PropositionFunnel;
import dev.vlfors.chainnews.events.internal.application.extraction.PropositionRepairPolicy;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaim;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationPropositionValidator;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PropositionGoldTest {
    private final ObjectMapper json = new ObjectMapper();
    private final EventExtractionResponseDecoder decoder =
            new EventExtractionResponseDecoder(new EventExtractionJsonSchemaValidator(json), json);
    private final RelationPropositionValidator validator = new RelationPropositionValidator();

    @Test
    void frozenGoldKeepsDirectionPolarityAndRejectionReasons() throws Exception {
        var gold = json.readTree(getClass()
                .getResourceAsStream("/fixtures/event-extraction/proposition-gold-v1.json")
                .readAllBytes());
        assertThat(gold.path("version").asString()).isEqualTo("proposition-gold-v1");
        var extractor = new DeterministicSemanticExtractor();
        assertThat(extractor.extract("a sentence the frozen extractor has never seen"))
                .isEqualTo("{\"eventMentions\":[],\"relationClaims\":[]}");
        var positive = List.of("X01", "X04", "X05", "F12");
        for (var item : gold.path("cases")) {
            var segment = item.path("segment").asString();
            var decoded = decoder.decode(extractor.extract(segment));
            var mentions = new HashMap<Integer, Integer>();
            for (var index = 0; index < decoded.mentions().size(); index++) mentions.put(index, index);
            var outcome = validator.validate(
                    decoded.relationClaims(),
                    mentions,
                    List.of(new ArticleSegment(
                            "P001",
                            0,
                            item.path("segment").asString().length(),
                            item.path("segment").asString())));
            var funnel = PropositionFunnel.of(
                    item.path("expectedPositive").asBoolean() ? 1 : 0,
                    item.path("claim").isObject() ? 1 : 0,
                    decoded.relationClaims(),
                    outcome);
            if (positive.contains(item.path("id").asString())) {
                assertThat(decoded.mentions()).hasSize(2);
                assertThat(outcome.claims()).hasSize(1);
                var claim = outcome.claims().getFirst();
                assertThat(claim.polarity()).isEqualTo(RelationClaim.Polarity.SUPPORTS);
                assertThat(claim.negated()).isFalse();
                assertThat(claim.evidence())
                        .singleElement()
                        .extracting(RelationClaim.Evidence::quote)
                        .isEqualTo(item.path("claim").path("quote").asString());
            }
            if ("X05".equals(item.path("id").asString())) {
                assertThat(outcome.claims().getFirst().cue()).isNull();
            }
            if ("X01".equals(item.path("id").asString())) {
                assertThat(outcome.claims().getFirst().cue()).isEqualTo("after");
            }
            if ("COMMON_CAUSE".equals(item.path("id").asString())) {
                assertThat(outcome.claims()).isEmpty();
                assertThat(funnel.rejectionReasons()).containsEntry("NOT_AN_EXPLANATION", 1);
            }
            if ("CHRONOLOGY".equals(item.path("id").asString())) {
                assertThat(outcome.claims()).isEmpty();
                assertThat(funnel.rejectionReasons()).containsEntry("NOT_AN_EXPLANATION", 1);
                assertThat(PropositionRepairPolicy.structuralRepair("NOT_AN_EXPLANATION"))
                        .isFalse();
            }
            if ("DENIAL".equals(item.path("id").asString())) {
                assertThat(outcome.claims())
                        .singleElement()
                        .extracting(RelationClaim::polarity, RelationClaim::negated)
                        .containsExactly(RelationClaim.Polarity.DENIES, true);
            }
            if ("HEDGING".equals(item.path("id").asString())) {
                assertThat(outcome.claims().getFirst().hedged()).isTrue();
            }
            if ("MISSING_MENTION".equals(item.path("id").asString())) {
                assertThat(funnel.rejectionReasons()).containsEntry("UNKNOWN_MENTION_KEY", 1);
                assertThat(PropositionRepairPolicy.structuralRepair("UNKNOWN_MENTION_KEY"))
                        .isTrue();
                assertThat(PropositionRepairPolicy.structuralRepair("INVALID_CUE"))
                        .isFalse();
            }
        }
    }
}
