package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegment;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RejectedRelationClaim;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaim;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationPropositionValidator;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReferenceDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTimeDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaimDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.extraction.TriggerDraft;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractionResponseException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class EventExtractionResponseDecoderTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EventExtractionResponseDecoder decoder =
            new EventExtractionResponseDecoder(new EventExtractionJsonSchemaValidator(objectMapper), objectMapper);

    @Test
    void decodesACompleteResponseIntoApplicationDrafts() throws IOException {
        var result = decoder.decode(readFixture("fixtures/event-extraction/event-types/finance.json"));

        assertThat(result.relationClaims()).isEmpty();
        assertThat(result.mentions())
                .containsExactly(new EventMentionDraft(
                        null,
                        "Northstar invested in Acme",
                        EventModality.OCCURRED,
                        new TriggerDraft("invested", "P001"),
                        List.of(
                                new EventArgumentDraft(null, "Northstar", "P001", "INVESTOR"),
                                new EventArgumentDraft(null, "Acme", "P001", "RECIPIENT")),
                        MentionedTimeDraft.unknown(),
                        List.of(new EvidenceReferenceDraft("P001")),
                        "FUNDING"));
    }

    @Test
    void returnsAnImmutableEmptyListForNoMentions() {
        var result = decoder.decode("{\"eventMentions\":[],\"relationClaims\":[]}");

        assertThat(result.mentions()).isEmpty();
        assertThat(result.mentions()).isUnmodifiable();
    }

    @Test
    void decodesAnOptionalTriggerAndExplicitTime() {
        var result = decoder.decode(responseWithExactTime());

        assertThat(result.mentions()).singleElement().satisfies(draft -> {
            assertThat(draft.trigger()).isNull();
            assertThat(draft.time())
                    .isEqualTo(new MentionedTimeDraft(
                            "2026-10-17", EventTimeKind.EXACT, TimeGranularity.DAY, "2026-10-17", null, "P002"));
        });
    }

    @Test
    void removesUnresolvedPhrasesFromUnknownTimeWithoutNormalizingContradictoryBounds() {
        var unsetBounds =
                responseWithExactTime().replace("\"EXACT\"", "\"UNKNOWN\"").replace("\"DAY\"", "\"UNKNOWN\"");
        var unresolved = unsetBounds.replace("\"start\": \"2026-10-17\"", "\"start\": null");

        assertThat(decoder.decode(unresolved).mentions())
                .singleElement()
                .extracting(EventMentionDraft::time)
                .isEqualTo(MentionedTimeDraft.unknown());
        assertThat(decoder.decode(unsetBounds).mentions())
                .singleElement()
                .extracting(mention -> mention.time().start())
                .isEqualTo("2026-10-17");
    }

    @Test
    void retainsAnUnknownRawTypeForLaterClassification() {
        var result =
                decoder.decode(responseWithExactTime().replace("\"SERVICE_OUTAGE\"", "\"PROTOCOL_GOVERNANCE_VOTE\""));

        assertThat(result.mentions()).singleElement().satisfies(draft -> {
            assertThat(draft.type()).isNull();
            assertThat(draft.rawTypeLabel()).isEqualTo("PROTOCOL_GOVERNANCE_VOTE");
            assertThat(draft.statement()).isEqualTo("Acme Cloud was unavailable");
            assertThat(draft.evidence()).containsExactly(new EvidenceReferenceDraft("P002"));
        });
    }

    @Test
    void retainsUnknownTypeAndRoleFromTheOpenContract() {
        var result = decoder.decode("""
                {"eventMentions":[{
                  "key":"E1","rawTypeLabel":"ETF_NET_OUTFLOW",
                  "statement":"Ethereum ETFs recorded net outflows","modality":"OCCURRED",
                  "arguments":[{"rawRoleLabel":"FUND_VEHICLE","value":"Ethereum ETFs","segmentId":"P001"}],
                  "time":{"expression":null,"kind":"UNKNOWN","granularity":"UNKNOWN",
                          "start":null,"end":null,"segmentId":null},
                  "evidence":[{"segmentId":"P001"}]
                }]}
                """);

        assertThat(result.mentions()).singleElement().satisfies(mention -> {
            assertThat(mention.type()).isNull();
            assertThat(mention.rawTypeLabel()).isEqualTo("ETF_NET_OUTFLOW");
            assertThat(mention.arguments()).singleElement().satisfies(argument -> {
                assertThat(argument.role()).isNull();
                assertThat(argument.rawRoleLabel()).isEqualTo("FUND_VEHICLE");
            });
        });
    }

    @Test
    void decodesSemanticCanonicalClassificationWithoutDependingOnRawLabelAliases() {
        var result = decoder.decode("""
                {"eventMentions":[{
                  "key":"E1","rawTypeLabel":"UNFAMILIAR_CRUDE_BENCHMARK_SURGE",
                  "canonicalType":"MARKET_MOVEMENT",
                  "statement":"The unfamiliar crude benchmark surged","modality":"OCCURRED",
                  "arguments":[{"rawRoleLabel":"UNFAMILIAR_BENCHMARK","canonicalRole":"ASSET",
                                "value":"The unfamiliar crude benchmark","segmentId":"P001"}],
                  "time":{"expression":null,"kind":"UNKNOWN","granularity":"UNKNOWN",
                          "start":null,"end":null,"segmentId":null},
                  "evidence":[{"segmentId":"P001"}]
                }]}
                """);

        assertThat(result.mentions()).singleElement().satisfies(mention -> {
            assertThat(mention.type()).isEqualTo(EventType.MARKET_MOVEMENT);
            assertThat(mention.rawTypeLabel()).isEqualTo("UNFAMILIAR_CRUDE_BENCHMARK_SURGE");
            assertThat(mention.arguments()).singleElement().satisfies(argument -> {
                assertThat(argument.role()).isEqualTo(EventArgumentRole.ASSET);
                assertThat(argument.rawRoleLabel()).isEqualTo("UNFAMILIAR_BENCHMARK");
            });
        });
    }

    @Test
    void keepsTheMentionOpenWhenTheCanonicalValuesAreNotInTheOntology() {
        var result = decoder.decode("""
                {"eventMentions":[{
                  "key":"E1","rawTypeLabel":"PROTOCOL_GOVERNANCE_VOTE",
                  "canonicalType":"PROTOCOL_DECISION",
                  "statement":"The protocol completed a governance vote","modality":"OCCURRED",
                  "arguments":[{"rawRoleLabel":"PROTOCOL","canonicalRole":"PROTOCOL",
                                "value":"The protocol","segmentId":"P001"}],
                  "time":{"expression":null,"kind":"UNKNOWN","granularity":"UNKNOWN",
                          "start":null,"end":null,"segmentId":null},
                  "evidence":[{"segmentId":"P001"}]
                }]}
                """);

        assertThat(result.mentions()).singleElement().satisfies(mention -> {
            assertThat(mention.type()).isNull();
            assertThat(mention.arguments().getFirst().role()).isNull();
            assertThat(mention.rawTypeLabel()).isEqualTo("PROTOCOL_GOVERNANCE_VOTE");
        });
    }

    @Test
    void malformedMentionAndLedgerItemsDoNotEraseAValidNeighbour() {
        var valid = outage("E1").replace("\"type\"", "\"rawTypeLabel\"");
        var result = decoder.decode("""
                {"eventMentions":[7,%s,{"statement":"missing type"}],
                 "coverageLedger":[7,{"unexpected":true}]}
                """.formatted(valid));

        assertThat(result.mentions())
                .singleElement()
                .extracting(EventMentionDraft::rawTypeLabel)
                .isEqualTo("SERVICE_OUTAGE");
        assertThat(result.coverageLedger()).hasSize(2);
    }

    @Test
    void malformedLedgerListDoesNotEscapeAsNullPointerException() {
        var result = decoder.decode("""
                {"eventMentions":[],
                 "coverageLedger":[{"segmentId":"P001","eventKeys":[null],
                                    "ignoredClaims":["NO_EVENT"]}]}
                """);

        assertThat(result.coverageLedger()).singleElement().satisfies(entry -> {
            assertThat(entry.segmentId()).isEqualTo("P001");
            assertThat(entry.eventKeys()).isNull();
            assertThat(entry.ignoredClaims()).containsExactly("NO_EVENT");
        });
    }

    @Test
    void rejectsASchemaViolationBeforeDecoding() {
        var response = "{\"eventMentions\":[],\"relationClaims\":[],\"provider\":\"ollama\"}";

        assertThatExceptionOfType(InvalidEventExtractionResponseException.class)
                .isThrownBy(() -> decoder.decode(response));
    }

    @Test
    void rejectsDuplicateJsonPropertiesWithoutExposingTheResponse() {
        var response = "{\"eventMentions\":[],\"relationClaims\":[],\"eventMentions\":[]}";

        assertThatExceptionOfType(EventExtractionResponseDecodingException.class)
                .isThrownBy(() -> decoder.decode(response))
                .withMessage("Validated LLM response could not be decoded")
                .isInstanceOf(EventExtractionResponseException.class)
                .withMessageNotContaining(response);
    }

    @Test
    void resolvesClaimKeysToDraftIndexes() {
        var result = decoder.decode(responseWithClaims("""
                {"causeKey": "E2", "effectKey": "E1", "kind": "EXPLICIT", "cue": "triggered",
                 "attribution": "AUTHOR", "attributedTo": null, "hedged": false, "negated": false,
                 "mechanism": null, "evidence": [{"segmentId": "P001", "quote": "The hack triggered an outflow"}]}
                """, "E1", "E2"));

        assertThat(result.mentions()).hasSize(2);
        assertThat(result.relationClaims()).singleElement().satisfies(claim -> {
            assertThat(claim.causeDraftIndex()).isEqualTo(1);
            assertThat(claim.effectDraftIndex()).isZero();
            assertThat(claim.kind()).isEqualTo("EXPLICIT");
            assertThat(claim.hedged()).isFalse();
            assertThat(claim.evidence())
                    .containsExactly(
                            new RelationClaimDraft.RelationClaimEvidenceDraft("P001", "The hack triggered an outflow"));
        });
    }

    @Test
    void aMalformedClaimBecomesAnIncompleteDraftInsteadOfFailingTheResponse() {
        var result = decoder.decode(responseWithClaims("""
                {"causeKey": 7, "kind": "SOMETIMES", "hedged": "no"}
                """, "E1", "E2"));

        assertThat(result.mentions()).hasSize(2);
        assertThat(result.relationClaims()).singleElement().satisfies(claim -> {
            assertThat(claim.causeDraftIndex()).isNull();
            assertThat(claim.effectDraftIndex()).isNull();
            assertThat(claim.kind()).isEqualTo("SOMETIMES");
            assertThat(claim.hedged()).isNull();
            assertThat(claim.evidence()).isEmpty();
        });
    }

    @Test
    void aKeyUsedByTwoMentionsResolvesToNothing() {
        var result = decoder.decode(responseWithClaims("""
                {"causeKey": "E1", "effectKey": "E2", "kind": "IMPLIED", "cue": "after",
                 "attribution": "AUTHOR", "attributedTo": null, "hedged": false, "negated": false,
                 "mechanism": null, "evidence": [{"segmentId": "P001", "quote": "after"}]}
                """, "E1", "E1"));

        assertThat(result.relationClaims()).singleElement().satisfies(claim -> {
            assertThat(claim.causeDraftIndex()).isNull();
            assertThat(claim.effectDraftIndex()).isNull();
        });
    }

    @Test
    void acceptsAnEventOnlyResponseWithoutRelationClaims() {
        assertThat(decoder.decode("{\"eventMentions\":[]}").relationClaims()).isEmpty();
    }

    private static String responseWithClaims(String claim, String firstKey, String secondKey) {
        return """
                {
                  "eventMentions": [%s, %s],
                  "relationClaims": [%s]
                }
                """.formatted(outage(firstKey), outage(secondKey), claim);
    }

    private static String outage(String key) {
        return """
                {"key": "%s", "type": "SERVICE_OUTAGE", "statement": "Acme Cloud was unavailable",
                 "modality": "OCCURRED", "arguments": [],
                 "time": {"expression": null, "start": null, "end": null, "kind": "UNKNOWN",
                          "granularity": "UNKNOWN", "segmentId": null},
                 "evidence": [{"segmentId": "P001"}]}
                """.formatted(key);
    }

    private static String responseWithExactTime() {
        return """
                {
                  "relationClaims": [],
                  "eventMentions": [
                    {
                      "key": "E1",
                      "type": "SERVICE_OUTAGE",
                      "statement": "Acme Cloud was unavailable",
                      "modality": "OCCURRED",
                      "arguments": [],
                      "time": {
                        "expression": "2026-10-17",
                        "start": "2026-10-17",
                        "end": null,
                        "kind": "EXACT",
                        "granularity": "DAY",
                        "segmentId": "P002"
                      },
                      "evidence": [{"segmentId": "P002"}]
                    }
                  ]
                }
                """;
    }

    @Test
    void decodesPropositionPassClaimsWithoutMentionsAndRejectsNonJson() {
        var claims = decoder.decodeClaims("""
                {"relationClaims":[{"causeKey":"M1","effectKey":"M2","authorPresentsAsExplanation":true,
                "polarity":"SUPPORTS","attribution":"AUTHOR","hedged":false,"negated":false,"evidence":[]}]}
                """, Map.of("M1", 0, "M2", 1));
        assertThat(claims).singleElement().satisfies(claim -> {
            assertThat(claim.causeDraftIndex()).isZero();
            assertThat(claim.effectDraftIndex()).isEqualTo(1);
            assertThat(claim.authorPresentsAsExplanation()).isTrue();
        });
        assertThatExceptionOfType(EventExtractionResponseDecodingException.class)
                .isThrownBy(() -> decoder.decodeClaims("not-json", Map.of()));
    }

    @Test
    void documentedPropositionPassJsonIsAcceptedAndAMissingFieldStaysRejected() {
        var first = "New export rules cut NVIDIA sales.";
        var second = "NVIDIA denied the link.";
        var segments = List.of(
                new ArticleSegment("P001", 0, first.length(), first),
                new ArticleSegment("P002", first.length() + 1, first.length() + 1 + second.length(), second));
        var keys = Map.of("M1", 0, "M2", 1);
        var mentions = Map.of(0, 0, 1, 1);
        var validator = new RelationPropositionValidator();
        var documented = """
                {"relationClaims":[
                  {"causeKey":"M1","effectKey":"M2","kind":null,"authorPresentsAsExplanation":true,
                   "polarity":"SUPPORTS","attribution":"AUTHOR","hedged":false,"negated":false,
                   "evidence":[{"segmentId":"P001","quote":"New export rules cut NVIDIA sales."}]},
                  {"causeKey":"M2","effectKey":"M1","kind":null,"authorPresentsAsExplanation":true,
                   "polarity":"DENIES","attribution":"ATTRIBUTED","attributedTo":"NVIDIA",
                   "hedged":true,"negated":true,
                   "evidence":[{"segmentId":"P002","quote":"NVIDIA denied the link."}]}
                ]}
                """;

        var accepted = validator.validate(decoder.decodeClaims(documented, keys), mentions, segments);

        assertThat(accepted.claims()).hasSize(2);
        assertThat(accepted.claims())
                .extracting(RelationClaim::attribution)
                .containsExactly(RelationClaim.Attribution.AUTHOR, RelationClaim.Attribution.ATTRIBUTED);
        assertThat(accepted.rejected()).isEmpty();
        var empty = validator.validate(decoder.decodeClaims("{\"relationClaims\":[]}", keys), mentions, segments);
        assertThat(empty.claims()).isEmpty();
        assertThat(empty.rejected()).isEmpty();
        var missing = """
                {"relationClaims":[{"causeKey":"M1","effectKey":"M2","kind":null,
                "authorPresentsAsExplanation":true,"polarity":"SUPPORTS","hedged":false,"negated":false,
                "evidence":[{"segmentId":"P001","quote":"New export rules cut NVIDIA sales."}]}]}
                """;
        assertThat(validator
                        .validate(decoder.decodeClaims(missing, keys), mentions, segments)
                        .rejected())
                .singleElement()
                .extracting(RejectedRelationClaim::reason)
                .isEqualTo("INVALID_ATTRIBUTION");
    }

    private static String readFixture(String resource) throws IOException {
        var classLoader = EventExtractionResponseDecoderTest.class.getClassLoader();
        try (var input =
                Objects.requireNonNull(classLoader.getResourceAsStream(resource), "Missing fixture: " + resource)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
