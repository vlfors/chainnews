package dev.vlfors.chainnews;

import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Focused REL-127 regression for the E01 -> E02 source-claim boundary. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CausalBenchmarkPropositionMatcherIT {
    @Autowired
    private JdbcClient db;

    @Test
    void openLabelsCountAsExtractedSourceContentWithoutClaimingCrossArticleBinding() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var pair = pair(dataset, "P05");
        var e02 = article("E02 open proposition");
        var articles = Map.of("E01", UUID.randomUUID(), "E02", e02);
        var run = extractionRun(e02);
        var cause = mention(run, 0, "MINE_SHUTDOWN", "Copper Ridge closure");
        var effect = mention(run, 1, "PRICE_INCREASE", "Copper futures rose 5%");
        var claim = claim(run, cause, effect);

        var trace = CausalBenchmarkPropositionMatcher.read(db, dataset, pair, articles);

        assertThat(trace.extracted()).isTrue();
        assertThat(trace.status()).isEqualTo(CausalBenchmarkPropositionMatcher.EXTRACTED_SOURCE_CLAIM);
        assertThat(trace.matchedClaim().claimId()).isEqualTo(claim);
        assertThat(trace.matchedClaim().cause().canonicalType()).isNull();
        assertThat(trace.matchedClaim().effect().canonicalType()).isNull();
        assertThat(trace.matchedClaim().cause().eventId()).isNull();
        assertThat(trace.matchedClaim().effect().eventId()).isNull();
        assertThat(PropositionLoss.stage(trace.extracted(), false, false, false))
                .isEqualTo("CANONICAL_LINK_MISSING");
    }

    @Test
    void aDifferentStoredClaimIsReportedAsEndpointMismatchRatherThanModelOmission() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var pair = pair(dataset, "P05");
        var e02 = article("E02 mismatched proposition");
        var articles = Map.of("E01", UUID.randomUUID(), "E02", e02);
        var run = extractionRun(e02);
        var cause = mention(run, 0, "SHIPPING_NOTICE", "A shipping notice was published");
        var effect = mention(run, 1, "PRICE_INCREASE", "Copper futures rose 5%");
        claim(run, cause, effect);

        var trace = CausalBenchmarkPropositionMatcher.read(db, dataset, pair, articles);

        assertThat(trace.extracted()).isFalse();
        assertThat(trace.status()).isEqualTo(CausalBenchmarkPropositionMatcher.CLAIM_ENDPOINT_MISMATCH);
        assertThat(trace.positiveClaimsConsidered()).isEqualTo(1);
        assertThat(trace.report()).satisfies(report -> {
            @SuppressWarnings("unchecked")
            var observed = (List<Map<String, Object>>) report.get("observedClaims");
            assertThat(observed).singleElement().satisfies(claimReport -> {
                @SuppressWarnings("unchecked")
                var endpoint = (Map<String, Object>) claimReport.get("cause");
                assertThat(endpoint)
                        .containsEntry("rawTypeLabel", "SHIPPING_NOTICE")
                        .containsEntry("statement", "A shipping notice was published");
            });
        });
    }

    @Test
    void aMappedSpeechWrapperCannotMatchAClosureEndpointByTextAlone() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var pair = pair(dataset, "P05");
        var e02 = article("E02 speech wrapper");
        var articles = Map.of("E01", UUID.randomUUID(), "E02", e02);
        var run = extractionRun(e02);
        var cause = mappedMention(run, 0, "PUBLIC_STATEMENT", "MINE_SHUTDOWN", "Copper Ridge closure");
        var effect = mappedMention(run, 1, "MARKET_MOVEMENT", "PRICE_INCREASE", "Copper futures rose 5%");
        claim(run, cause, effect);

        var trace = CausalBenchmarkPropositionMatcher.read(db, dataset, pair, articles);

        assertThat(trace.extracted()).isFalse();
        assertThat(trace.status()).isEqualTo(CausalBenchmarkPropositionMatcher.CLAIM_ENDPOINT_MISMATCH);
    }

    @Test
    void followsTheSourceClaimCanonicalPairInsteadOfTheCauseArticleAlias() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var pair = pair(dataset, "P05");
        var e02 = article("E02 self-sourced proposition");
        var articles = Map.of("E01", UUID.randomUUID(), "E02", e02);
        var run = extractionRun(e02);
        var cause = mention(run, 0, "MINE_SHUTDOWN", "Copper Ridge closure");
        var effect = mention(run, 1, "PRICE_INCREASE", "Copper futures rose 5%");
        var actualCause = event();
        var actualEffect = event();
        assign(cause, actualCause);
        assign(effect, actualEffect);
        claim(run, cause, effect);

        var trace = CausalBenchmarkPropositionMatcher.read(db, dataset, pair, articles);

        assertThat(trace.runtimePair())
                .contains(new CausalBenchmarkPropositionMatcher.RuntimePair(actualCause, actualEffect));
        assertThat(trace.report()).containsEntry("status", CausalBenchmarkPropositionMatcher.EXTRACTED_SOURCE_CLAIM);
    }

    @Test
    void runtimeEndpointsIncludeAssignedRestatementFromTheEffectArticle() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var pair = pair(dataset, "P05");
        var e01 = article("A fire closed the Copper Ridge mine on Wednesday");
        var e02 = article("Copper futures rose 5%. Traders cited the Copper Ridge closure");
        var articles = Map.of("E01", e01, "E02", e02);

        var sourceRun = extractionRun(e01);
        var originalMention =
                mappedMention(sourceRun, 0, "FACILITY_CLOSURE", "FACILITY_CLOSURE", "closed the Copper Ridge mine");
        var originalEvent = event();
        assign(originalMention, originalEvent);

        var effectRun = extractionRun(e02);
        var restatementMention =
                mappedMention(effectRun, 0, "FACILITY_CLOSURE", "FACILITY_CLOSURE", "Copper Ridge closure");
        var effectMention = mappedMention(effectRun, 1, "MARKET_MOVEMENT", "MARKET_MOVEMENT", "Copper futures rose 5%");
        var restatementEvent = event();
        var effectEvent = event();
        assign(restatementMention, restatementEvent);
        assign(effectMention, effectEvent);

        var equivalence = new CausalBenchmarkGoldEquivalence(db, dataset, articles);
        var causeEndpoints = equivalence.runtimeSideEndpoints(pair, "cause");

        assertThat(causeEndpoints.primaryEndpointIds()).containsExactly(originalEvent.toString());
        assertThat(causeEndpoints.allEndpointIds())
                .containsExactlyInAnyOrder(originalEvent.toString(), restatementEvent.toString());
        assertThat(equivalence.runtimeSideEndpointIds(pair, "effect")).containsExactly(effectEvent.toString());
    }

    @Test
    void goldMentionEventAliasesAndIncidentalRelationsStaySeparateFromUnexpectedAccepts() {
        // The frozen corpus has no incidental allowances. Add one for the fire in the source article.
        var dataset = (ObjectNode) ScriptedBenchmarkChat.readSet().deepCopy();
        var allowance = dataset.putArray("incidentalRelations").addObject();
        allowance.put("id", "fire-closure").put("article", "E01").put("reason", "Local cause of the closure");
        allowance.putArray("causeStatements").add("A fire");
        allowance.putArray("effectStatements").add("closed the Copper Ridge mine");

        var source = article("A fire closed the Copper Ridge mine");
        var effect = article("Copper futures rose 5% after the Copper Ridge closure");
        var articles = Map.of("E01", source, "E02", effect);
        var effectRun = extractionRun(effect);
        var closureMention = mention(effectRun, 0, "MINE_SHUTDOWN", "Copper Ridge closure");
        var priceMention = mention(effectRun, 1, "PRICE_INCREASE", "Copper futures rose 5%");
        var priceEvent = event();
        assign(priceMention, priceEvent);

        var sourceRun = extractionRun(source);
        var fireMention = mention(sourceRun, 0, "FIRE", "A fire");
        var originalClosure = mention(sourceRun, 1, "MINE_SHUTDOWN", "closed the Copper Ridge mine");
        var fireEvent = event();
        var closureEvent = event();
        assign(fireMention, fireEvent);
        assign(originalClosure, closureEvent);

        var accepted = List.<Map<String, Object>>of(
                Map.of("source", "mention:" + closureMention, "target", priceEvent.toString()),
                Map.of("source", fireEvent.toString(), "target", closureEvent.toString()),
                Map.of("source", closureEvent.toString(), "target", fireEvent.toString()));

        var audit = new CausalBenchmarkGoldEquivalence(db, dataset, articles).classifyAccepted(accepted);

        assertThat(audit.incidental())
                .singleElement()
                .satisfies(row -> assertThat(row).containsEntry("incidentalRelation", "fire-closure"));
        assertThat(audit.unexpected())
                .singleElement()
                .satisfies(row -> assertThat(row)
                        .containsEntry("source", closureEvent.toString())
                        .containsEntry("target", fireEvent.toString()));
    }

    private UUID article(String title) {
        var id = UUID.randomUUID();
        db.sql("""
                INSERT INTO articles(id,article_key,publisher,canonical_url,title,content,content_fingerprint,
                    language,published_at,processing_state)
                VALUES (:id,:key,'Benchmark scorer',:url,:title,:content,:fingerprint,'en',now(),'COMPLETED')
                """)
                .param("id", id)
                .param("key", hash("article|" + id))
                .param("url", "https://benchmark.test/" + id)
                .param("title", title)
                .param("content", title)
                .param("fingerprint", hash("content|" + id))
                .update();
        return id;
    }

    private UUID extractionRun(UUID article) {
        var id = UUID.randomUUID();
        db.sql("""
                INSERT INTO event_extraction_runs(id,article_id,content_hash,segmenter_version,extractor_version,
                    prompt_version,schema_version,model,mention_count,result)
                VALUES (:id,:article,:hash,'segmenter-v1','extractor-v1','prompt-v11','schema-v8','scripted',2,'{}')
                """)
                .param("id", id)
                .param("article", article)
                .param("hash", hash("run|" + id))
                .update();
        return id;
    }

    private UUID mention(UUID run, int index, String rawType, String statement) {
        var id = UUID.randomUUID();
        db.sql("""
                INSERT INTO event_mentions(id,extraction_run_id,mention_index,event_type,raw_type_label,mention_key,
                    classification_state,statement,modality,arguments,event_time,evidence)
                VALUES (:id,:run,:index,NULL,:raw,:key,'UNCLASSIFIED',:statement,'OCCURRED','[]','{}',
                    CAST(:evidence AS JSONB))
                """)
                .param("id", id)
                .param("run", run)
                .param("index", index)
                .param("raw", rawType)
                .param("key", hash("mention|" + id))
                .param("statement", statement)
                .param(
                        "evidence",
                        "[{\"text\":\"" + statement + "\",\"startOffset\":0,\"endOffset\":" + statement.length()
                                + ",\"segmentId\":\"P001\"}]")
                .update();
        return id;
    }

    private UUID mappedMention(UUID run, int index, String canonicalType, String rawType, String statement) {
        var id = mention(run, index, rawType, statement);
        db.sql("""
                UPDATE event_mentions SET event_type=:type,classification_state='MAPPED' WHERE id=:id
                """).param("type", canonicalType).param("id", id).update();
        return id;
    }

    private UUID event() {
        var id = UUID.randomUUID();
        db.sql("""
                INSERT INTO events(id,canonical_type,canonical_constraints,membership_version,lifecycle_status)
                VALUES (:id,'OTHER','{}'::jsonb,0,'OCCURRED')
                """).param("id", id).update();
        return id;
    }

    private void assign(UUID mention, UUID event) {
        db.sql("""
                INSERT INTO event_mention_assignments(id,mention_id,event_id,assignment_version,
                    resolution_policy_version,active)
                VALUES (:id,:mention,:event,1,'gold-equivalence-test-v1',TRUE)
                """)
                .param("id", UUID.randomUUID())
                .param("mention", mention)
                .param("event", event)
                .update();
    }

    private UUID claim(UUID run, UUID cause, UUID effect) {
        var id = UUID.randomUUID();
        db.sql("""
                INSERT INTO event_relation_claims(id,extraction_run_id,claim_index,cause_mention_id,
                    effect_mention_id,kind,cue,attribution,attributed_to,hedged,negated,mechanism,evidence,
                    contract_version,author_presents_as_explanation,polarity,extractor_contract_version)
                VALUES (:id,:run,0,:cause,:effect,NULL,'after','AUTHOR',NULL,FALSE,FALSE,NULL,
                    '[{\"segmentId\":\"P001\",\"quote\":\"Copper Ridge closure removed near-term supply\"}]',
                    2,TRUE,'SUPPORTS','semantic-proposition-v2')
                """)
                .param("id", id)
                .param("run", run)
                .param("cause", cause)
                .param("effect", effect)
                .update();
        return id;
    }

    private static JsonNode pair(JsonNode dataset, String id) {
        for (var pair : dataset.path("pairs")) if (id.equals(pair.path("id").asString())) return pair;
        throw new IllegalArgumentException("missing pair " + id);
    }

    private static String hash(String value) {
        return ValidationFingerprint.sha256(value);
    }
}
