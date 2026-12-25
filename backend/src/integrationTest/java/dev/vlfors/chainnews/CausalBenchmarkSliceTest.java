package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.adapter.llm.EventExtractionJsonSchemaValidator;
import dev.vlfors.chainnews.events.internal.adapter.llm.EventExtractionPromptFactory;
import dev.vlfors.chainnews.events.internal.adapter.llm.EventExtractionResponseDecoder;
import dev.vlfors.chainnews.events.internal.adapter.llm.RequiredRoleRepairPromptFactory;
import dev.vlfors.chainnews.events.internal.adapter.llm.RequiredRoleRepairResponseDecoder;
import dev.vlfors.chainnews.events.internal.adapter.llm.SpringAiEventExtractor;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegmenter;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraftConverter;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionValidator;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractArticleEvents;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkSliceTest {

    @Test
    void implicitDiagnosticKeepsAllV6ClassesAndOwnerThresholds() {
        var original = ScriptedBenchmarkChat.readSet();
        var slice = CausalBenchmarkSlice.implicitDiagnostic(original);

        assertThat(original.has("diagnosticProfile")).isFalse();
        assertThat(slice.path("articles")).isEqualTo(original.path("articles")).hasSize(19);
        assertThat(slice.path("pairs")).isEqualTo(original.path("pairs")).hasSize(10);
        assertThat(slice.path("diagnosticProfile").path("version").asString())
                .isEqualTo(CausalBenchmarkSlice.IMPLICIT_DIAGNOSTIC_VARIANT);
        assertThat(slice.path("diagnosticProfile")
                        .path("maximumSelectedPairsPerTarget")
                        .asInt())
                .isEqualTo(100);
        assertThat(slice.path("diagnosticProfile")
                        .path("requiredImplicitPositivePairs")
                        .asInt())
                .isEqualTo(4);
        assertThat(slice.path("diagnosticProfile")
                        .path("requiredHardNegativePairs")
                        .asInt())
                .isEqualTo(2);
        assertThat(slice.path("diagnosticProfile")
                        .path("minimumOverallStrictAccuracy")
                        .asDouble())
                .isEqualTo(0.8);
        assertThat(slice.path("diagnosticProfile")
                        .path("minimumFinalDecisionCompletion")
                        .asDouble())
                .isEqualTo(0.8);
        assertThat(slice.path("diagnosticProfile")
                        .path("minimumSelectedPairPreflightPercent")
                        .asInt())
                .isEqualTo(75);
        assertThat(slice.path("diagnosticProfile")
                        .path("minimumImplicitPositiveRecall")
                        .asDouble())
                .isEqualTo(1.0);
        assertThat(CausalBenchmarkSetValidator.validate(slice)).isEmpty();
    }

    @Test
    void metamorphicV6RewritesGroundedMechanismStatementsWithTheArticles() {
        var transformed = CausalBenchmarkMetamorphic.transform(
                ScriptedBenchmarkChat.readSet(),
                131L,
                JsonMapper.builder().build());

        assertThat(CausalBenchmarkSetValidator.validate(transformed)).isEmpty();
        assertThat(CausalBenchmarkMetamorphic.goldSemantics(transformed))
                .isEqualTo(CausalBenchmarkMetamorphic.goldSemantics(ScriptedBenchmarkChat.readSet()));
    }

    @Test
    void scriptedExtractionAndEmbeddingsStayOffTheNetwork() {
        var json = JsonMapper.builder().build();
        var slice = CausalBenchmarkSlice.implicitDiagnostic(ScriptedBenchmarkChat.readSet());
        JsonNode article = null;
        for (var item : slice.path("articles")) {
            if ("E01".equals(item.path("id").asString())) article = item;
        }
        assertThat(article).isNotNull();
        var user = json.writeValueAsString(json.createObjectNode()
                .set(
                        "untrustedArticle",
                        json.createObjectNode()
                                .put("title", article.path("title").asString())
                                .set(
                                        "segments",
                                        json.createArrayNode()
                                                .add(json.createObjectNode()
                                                        .put("id", "P001")
                                                        .put(
                                                                "text",
                                                                article.path("content")
                                                                        .asString())))));
        var chat = new ScriptedBenchmarkChat(slice);
        var response = chat.call(new Prompt(List.of(new SystemMessage("Event Extraction"), new UserMessage(user))));
        assertThat(response.getResult().getOutput().getText()).contains("FACILITY_CLOSURE");
        var repair = chat.call(new Prompt(List.of(
                new SystemMessage("Do not reconsider the decision."),
                new UserMessage("{\"evidenceId\":\"00000000-0000-0000-0000-000000000001\"}"))));
        assertThat(repair.getResult().getOutput().getText()).contains("LLM_UNRESOLVED");
        var requiredRoleRepair =
                chat.call(new Prompt(List.of(new SystemMessage("Required-Role Repair"), new UserMessage("{}"))));
        assertThat(requiredRoleRepair.getResult().getOutput().getText()).isEqualTo("{\"patches\":[]}");
        assertThat(chat.stages())
                .contains("extraction", "review-repair", "required-role-repair")
                .doesNotContain("unknown");
        var mine = ScriptedBenchmarkChat.vector("description: closed the Copper Ridge mine");
        var drug = ScriptedBenchmarkChat.vector("description: approved Neurava for hospital use");
        assertThat(mine).containsExactly(ScriptedBenchmarkChat.vector("description: Copper Ridge closure"));
        assertThat(drug).containsExactly(ScriptedBenchmarkChat.vector("description: regulatory approval"));
        assertThat(mine).isNotEqualTo(drug);
    }

    @Test
    void causalEndpointRecoveryRestoresOnlyTheExplicitClaimsOffline() {
        var json = JsonMapper.builder().build();
        var slice = CausalBenchmarkSlice.implicitDiagnostic(ScriptedBenchmarkChat.readSet());
        var chat = new ScriptedBenchmarkChat(slice);
        var promptFactory = new EventExtractionPromptFactory(json, true);
        var extractor = new SpringAiEventExtractor(
                chat,
                promptFactory,
                new EventExtractionResponseDecoder(new EventExtractionJsonSchemaValidator(json, true), json),
                new RequiredRoleRepairPromptFactory(json, promptFactory),
                new RequiredRoleRepairResponseDecoder(json),
                "scripted-luna");
        var articlesWithClaims = new HashSet<String>();

        for (var node : slice.path("articles")) {
            var article = new ArticleForExtraction(
                    UUID.randomUUID(),
                    node.path("title").asString(),
                    Instant.parse(node.path("publishedAt").asString()),
                    "en",
                    node.path("content").asString());
            var result = new ExtractArticleEvents(
                            new ArticleSegmenter(),
                            extractor,
                            new EventMentionDraftConverter(new EventMentionValidator()),
                            true)
                    .execute(article);
            var id = node.path("id").asString();
            assertThat(result.mentions()).as(id).hasSize(node.path("expectedMentions").size());
            if (!result.relationClaims().isEmpty()) {
                assertThat(result.relationClaims()).as(id).hasSize(1);
                articlesWithClaims.add(id);
            }
        }

        assertThat(articlesWithClaims).containsExactlyInAnyOrder("E02", "E04");
        assertThat(chat.stages().stream()
                        .filter("causal-endpoint-recovery"::equals)
                        .count())
                .isEqualTo(slice.path("articles").size());
        assertThat(chat.failures()).isEmpty();
    }

    @Test
    void scriptedAnalysisUsesAnonymizedCatalogTypesNotOnlyArticleMembership() {
        var slice = CausalBenchmarkSlice.implicitDiagnostic(ScriptedBenchmarkChat.readSet());
        var chat = new ScriptedBenchmarkChat(slice);
        var accepted =
                chat.call(new Prompt(List.of(new SystemMessage("Causal hypothesis assessment"), new UserMessage("""
                        {"events":[{"ref":"v1","type":"FACILITY_CLOSURE"},
                                   {"ref":"v2","type":"MARKET_MOVEMENT"}],
                         "evidence":[{"ref":"e1","eventRef":"v1","statement":"closed the Copper Ridge mine"},
                                     {"ref":"e2","eventRef":"v2","statement":"Copper futures rose 5%"}],
                         "groups":[{"ref":"g1","targetEventRef":"v2",
                                    "pairs":[{"ref":"c1","sourceEventRef":"v1"}]}]}
                        """))));
        var wrongSide =
                chat.call(new Prompt(List.of(new SystemMessage("Causal hypothesis assessment"), new UserMessage("""
                        {"events":[{"ref":"v1","type":"MARKET_MOVEMENT"},
                                   {"ref":"v2","type":"MARKET_MOVEMENT"}],
                         "evidence":[{"ref":"e1","eventRef":"v1","statement":"closed the Copper Ridge mine"},
                                     {"ref":"e2","eventRef":"v2","statement":"Copper futures rose 5%"}],
                         "groups":[{"ref":"g1","targetEventRef":"v2",
                                    "pairs":[{"ref":"c1","sourceEventRef":"v1"}]}]}
                        """))));
        var equivalentCauseEndpoints =
                chat.call(new Prompt(List.of(new SystemMessage("Causal hypothesis assessment"), new UserMessage("""
                        {"events":[{"ref":"v1","type":"FACILITY_CLOSURE"},
                                   {"ref":"v2","type":"FACILITY_CLOSURE"}],
                         "evidence":[{"ref":"e1","eventRef":"v1","statement":"closed the Copper Ridge mine"},
                                     {"ref":"e2","eventRef":"v2","statement":"Copper Ridge closure"}],
                         "groups":[{"ref":"g1","targetEventRef":"v2",
                                    "pairs":[{"ref":"c1","sourceEventRef":"v1"}]}]}
                        """))));

        assertThat(accepted.getResult().getOutput().getText()).contains("SUPPORTED");
        assertThat(wrongSide.getResult().getOutput().getText()).contains("UNDETERMINED");
        assertThat(equivalentCauseEndpoints.getResult().getOutput().getText()).contains("UNDETERMINED");
    }

    @Test
    void scriptedOpenReviewRecognizesThePromotedP06Dossier() {
        var chat = new ScriptedBenchmarkChat(ScriptedBenchmarkChat.readSet());
        var sourceEvent = UUID.randomUUID();
        var targetEvent = UUID.randomUUID();
        var sourceEndpoint = UUID.randomUUID();
        var targetEndpoint = UUID.randomUUID();
        var sourceArticle = UUID.randomUUID();
        var targetArticle = UUID.randomUUID();
        chat.registerArticle("E03", sourceArticle);
        chat.registerArticle("E04", targetArticle);
        // A later canonical rebind can move the E03 mention after the fixture/event map was captured.
        chat.registerEvent("E04", sourceEvent.toString(), "REGULATORY_DECISION");
        chat.registerEvent("E04", targetEvent.toString(), "MARKET_MOVEMENT");

        var response = chat.call(new Prompt(List.of(new SystemMessage("final reviewer"), new UserMessage("""
                {"dossier":{"hypothesis":{
                    "source":{"eventId":"%s","endpointId":"%s","statement":"regulatory approval"},
                    "target":{"eventId":"%s","endpointId":"%s",
                              "statement":"Shares of Neurava's developer advanced 9%%"}},
                    "evidenceCatalog":[
                      {"evidenceId":"%s","endpointId":"%s","articleId":"%s",
                       "statement":"approved Neurava for hospital use"},
                      {"evidenceId":"%s","endpointId":"%s","articleId":"%s",
                       "statement":"Shares of Neurava's developer rose 9%%"},
                      {"evidenceId":"%s","causeEndpointId":"%s","effectEndpointId":"%s",
                       "statement":"regulatory approval caused investors to reprice sales forecasts",
                       "kind":"RELATION_CLAIM"}]}}
                """.formatted(
                        sourceEvent,
                        sourceEndpoint,
                        targetEvent,
                        targetEndpoint,
                        "1".repeat(64),
                        sourceEndpoint,
                        sourceArticle,
                        "2".repeat(64),
                        targetEndpoint,
                        targetArticle,
                        "3".repeat(64),
                        sourceEndpoint,
                        targetEndpoint)))));

        assertThat(response.getResult().getOutput().getText()).contains("\"outcome\":\"LLM_ACCEPT\"");
    }

    @Test
    void scriptedOpenReviewUsesEndpointEvidenceWhenTheRuntimeEventMapIsLate() {
        var chat = new ScriptedBenchmarkChat(ScriptedBenchmarkChat.readSet());
        var sourceEvent = UUID.randomUUID();
        var targetEvent = UUID.randomUUID();
        var sourceEndpoint = UUID.randomUUID();
        var targetEndpoint = UUID.randomUUID();
        var sourceArticle = UUID.randomUUID();
        var targetArticle = UUID.randomUUID();
        chat.registerArticle("E01", sourceArticle);
        chat.registerArticle("E02", targetArticle);

        var response = openReview(
                chat,
                sourceEvent,
                targetEvent,
                sourceEndpoint,
                targetEndpoint,
                sourceArticle,
                targetArticle,
                "UNSEEN_SCRIPTED_FACILITY_CLOSURE",
                "UNSEEN_SCRIPTED_MARKET_MOVEMENT",
                "closed the Copper Ridge mine",
                "Copper futures rose 5%");

        assertThat(response).contains("\"outcome\":\"LLM_ACCEPT\"");
    }

    @Test
    void scriptedOpenReviewRejectsAnEventWideAliasWithoutEndpointStatementGrounding() {
        var chat = new ScriptedBenchmarkChat(ScriptedBenchmarkChat.readSet());
        var sourceEvent = UUID.randomUUID();
        var targetEvent = UUID.randomUUID();
        var sourceEndpoint = UUID.randomUUID();
        var targetEndpoint = UUID.randomUUID();
        var sourceArticle = UUID.randomUUID();
        var targetArticle = UUID.randomUUID();
        chat.registerEvent("E01", sourceEvent.toString(), "FACILITY_CLOSURE");
        chat.registerEvent("E02", targetEvent.toString(), "MARKET_MOVEMENT");

        var response = openReview(
                chat,
                sourceEvent,
                targetEvent,
                sourceEndpoint,
                targetEndpoint,
                sourceArticle,
                targetArticle,
                "UNSEEN_SCRIPTED_FACILITY_CLOSURE",
                "UNSEEN_SCRIPTED_MARKET_MOVEMENT",
                "inventory planning discussion",
                "unrelated market commentary");

        assertThat(response).contains("\"outcome\":\"LLM_UNRESOLVED\"");
    }

    @Test
    void scriptedLegacyReviewRejectsEvidenceKnownOnlyThroughTheEventWideAlias() {
        var chat = new ScriptedBenchmarkChat(ScriptedBenchmarkChat.readSet());
        var sourceEvent = UUID.randomUUID();
        var targetEvent = UUID.randomUUID();
        chat.registerEvent("E01", sourceEvent.toString(), "FACILITY_CLOSURE");
        chat.registerEvent("E02", targetEvent.toString(), "MARKET_MOVEMENT");

        var response = chat.call(new Prompt(List.of(new SystemMessage("final reviewer"), new UserMessage("""
                {"analysis":{"sourceEventId":"%s","targetEventId":"%s","evidenceCatalog":[
                  {"evidenceId":"%s","eventId":"%s","articleId":"%s",
                   "statement":"the mine will close tomorrow"},
                  {"evidenceId":"%s","eventId":"%s","articleId":"%s",
                   "statement":"Copper futures advanced strongly"}]}}
                """.formatted(
                                sourceEvent,
                                targetEvent,
                                "1".repeat(64),
                                sourceEvent,
                                UUID.randomUUID(),
                                "2".repeat(64),
                                targetEvent,
                                UUID.randomUUID())))))
                .getResult()
                .getOutput()
                .getText();

        assertThat(response).contains("\"outcome\":\"LLM_UNRESOLVED\"");
    }

    @Test
    void scriptedOpenReviewDoesNotLetAnUnderspecifiedShuffledPairShadowP05() {
        var dataset = CausalBenchmarkSlice.implicitDiagnostic(CausalBenchmarkMetamorphic.transform(
                ScriptedBenchmarkChat.readSet(), 116L, JsonMapper.builder().build()));
        // The competing pair has compatible types but no matching endpoint evidence.
        var competing = dataset.withArray("pairs").insertObject(0);
        competing.put("id", "unrelated").put("cause", "E01").put("effect", "E04").put("expectedDecision", "DEFER");
        competing.putArray("causeTypes").add("FACILITY_CLOSURE");
        competing.putArray("effectTypes").add("MARKET_MOVEMENT");
        var chat = new ScriptedBenchmarkChat(dataset);
        var sourceEvent = UUID.randomUUID();
        var targetEvent = UUID.randomUUID();
        var sourceEndpoint = UUID.randomUUID();
        var targetEndpoint = UUID.randomUUID();
        var article = UUID.randomUUID();
        chat.registerArticle("E02", article);

        var response = openReview(
                chat,
                sourceEvent,
                targetEvent,
                sourceEndpoint,
                targetEndpoint,
                article,
                article,
                "UNSEEN_SCRIPTED_FACILITY_CLOSURE",
                "UNSEEN_SCRIPTED_MARKET_MOVEMENT",
                "Copper Ridge closure",
                "Copper futures advanced 5%");

        assertThat(response).contains("\"outcome\":\"LLM_ACCEPT\"");
        assertThat(chat.mechanismDiagnostics())
                .anySatisfy(
                        diagnostic -> assertThat(diagnostic).containsEntry("reason", "MATCHED_GOLD_PAIR:P05:ACCEPT"));
    }

    @Test
    void everyDiagnosticArticleDecodes() {
        var json = JsonMapper.builder().build();
        var slice = CausalBenchmarkSlice.implicitDiagnostic(ScriptedBenchmarkChat.readSet());
        var chat = new ScriptedBenchmarkChat(slice);
        var decoder = new EventExtractionResponseDecoder(new EventExtractionJsonSchemaValidator(json, true), json);
        var mentions = new EventMentionValidator();
        var segmenter = new ArticleSegmenter();
        for (var article : slice.path("articles")) {
            var extracted = new ArticleForExtraction(
                    UUID.randomUUID(),
                    article.path("title").asString(),
                    Instant.parse(article.path("publishedAt").asString()),
                    "en",
                    article.path("content").asString());
            var segments = segmenter.segment(extracted);
            var user = json.createObjectNode();
            var body = user.putObject("untrustedArticle");
            body.put("title", extracted.title());
            var segmentNodes = body.putArray("segments");
            for (var segment : segments) {
                segmentNodes.addObject().put("id", segment.id()).put("text", segment.text());
            }
            var response = chat.call(new Prompt(
                    List.of(new SystemMessage("Event Extraction"), new UserMessage(json.writeValueAsString(user)))));
            var draft = decoder.decode(response.getResult().getOutput().getText());
            for (var mention : draft.mentions()) {
                mentions.validate(mention, segments);
            }
        }
    }

    private static String openReview(
            ScriptedBenchmarkChat chat,
            UUID sourceEvent,
            UUID targetEvent,
            UUID sourceEndpoint,
            UUID targetEndpoint,
            UUID sourceArticle,
            UUID targetArticle,
            String sourceType,
            String targetType,
            String sourceStatement,
            String targetStatement) {
        return chat.call(new Prompt(List.of(new SystemMessage("final reviewer"), new UserMessage("""
                {"dossier":{"hypothesis":{
                    "source":{"eventId":"%s","endpointId":"%s","rawPredicate":"%s","statement":"%s"},
                    "target":{"eventId":"%s","endpointId":"%s","rawPredicate":"%s","statement":"%s"}},
                    "evidenceCatalog":[
                      {"evidenceId":"%s","endpointId":"%s","articleId":"%s",
                       "statement":"%s","kind":"SOURCE_MENTION"},
                      {"evidenceId":"%s","endpointId":"%s","articleId":"%s",
                       "statement":"%s","kind":"TARGET_MENTION"},
                      {"evidenceId":"%s","causeEndpointId":"%s","effectEndpointId":"%s",
                       "statement":"the source claim binds these exact endpoints","kind":"RELATION_CLAIM"}]}}
                """.formatted(
                                sourceEvent,
                                sourceEndpoint,
                                sourceType,
                                sourceStatement,
                                targetEvent,
                                targetEndpoint,
                                targetType,
                                targetStatement,
                                "1".repeat(64),
                                sourceEndpoint,
                                sourceArticle,
                                sourceStatement,
                                "2".repeat(64),
                                targetEndpoint,
                                targetArticle,
                                targetStatement,
                                "3".repeat(64),
                                sourceEndpoint,
                                targetEndpoint)))))
                .getResult()
                .getOutput()
                .getText();
    }
}
