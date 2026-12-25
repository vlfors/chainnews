package dev.vlfors.chainnews;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateOpenHypothesisStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSemanticHypothesisStore;
import dev.vlfors.chainnews.candidates.targetsets.CandidateOpenHypothesisChanged;
import dev.vlfors.chainnews.causality.internal.application.port.OpenCandidateHydrationStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenCandidateIntakeStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisSnapshotFactory;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisWorkStore;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisLedger;
import dev.vlfors.chainnews.causality.analysisresults.OpenAssessmentVerification;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelRoute;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCall;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointDiscoveryReader;
import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointReference;
import dev.vlfors.chainnews.events.causalendpoints.OpenCausalPropositionChanged;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import java.sql.Types;
import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "chainnews.causality.enabled=false")
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class OpenCandidateEndpointPersistenceIT {
    @Autowired
    private CandidateOpenHypothesisStore candidates;

    @Autowired
    private CandidateSemanticHypothesisStore semanticCandidates;

    @Autowired
    private CausalEndpointDiscoveryReader discovery;

    @Autowired
    private OpenCandidateIntakeStore causalIntake;

    @Autowired
    private OpenCandidateHydrationStore hydration;

    @Autowired
    private OpenHypothesisSnapshotFactory snapshots;

    @Autowired
    private CausalHypothesisLedger ledger;

    @Autowired
    private OpenHypothesisWorkStore work;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ObjectMapper json;

    @Test
    void unresolvedMentionIsTheCandidateEndpointAndAdmissibleEventsRemainHints() {
        var bindingId = UUID.randomUUID();
        var mentionId = UUID.randomUUID();
        var targetMentionId = UUID.randomUUID();
        var targetEventId = UUID.randomUUID();
        var admissible = List.of(UUID.randomUUID(), UUID.randomUUID());
        var source = endpoint(mentionId, CausalEndpointReference.Kind.MENTION, null, "a".repeat(64));
        var target = endpoint(targetMentionId, CausalEndpointReference.Kind.EVENT, targetEventId, "b".repeat(64));
        var changed = proposition(
                UUID.randomUUID(), bindingId, 1, "PENDING_CAUSE_BINDING", source, target, admissible, "c".repeat(64));

        assertThat(candidates.apply(changed)).isEqualTo(CandidateOpenHypothesisStore.Outcome.APPLIED);

        var stored = jdbc.sql("""
                SELECT source_endpoint_id,source_endpoint_kind,source_event_id,target_event_id,
                       admissible_event_ids,discovery_state
                FROM candidate_open_hypotheses WHERE binding_id=:id
                """)
                .param("id", bindingId)
                .query((row, number) -> new StoredCandidate(
                        row.getObject("source_endpoint_id", UUID.class),
                        row.getString("source_endpoint_kind"),
                        row.getObject("source_event_id", UUID.class),
                        row.getObject("target_event_id", UUID.class),
                        List.of((UUID[]) row.getArray("admissible_event_ids").getArray()),
                        row.getString("discovery_state")))
                .single();
        assertThat(stored.sourceEndpointId()).isEqualTo(mentionId);
        assertThat(stored.sourceKind()).isEqualTo("MENTION");
        assertThat(stored.sourceEventId()).isNull();
        assertThat(stored.targetEventId()).isEqualTo(targetEventId);
        assertThat(stored.admissible()).containsExactlyElementsOf(admissible);
        assertThat(stored.admissible()).doesNotContain(stored.sourceEndpointId());
        assertThat(stored.state()).isEqualTo("QUEUED");

        var outbound = jdbc.sql("""
                SELECT payload::text FROM outbox_events
                WHERE aggregate_type='CAUSAL_OPEN_CANDIDATE' AND aggregate_version=1
                  AND event_type=:type
                  AND payload->>'bindingId'=:binding
                """)
                .param("type", CandidateOpenHypothesisChanged.EVENT_TYPE)
                .param("binding", bindingId.toString())
                .query(String.class)
                .single();
        var candidate = json.readValue(outbound, CandidateOpenHypothesisChanged.class);
        assertThat(candidate.source()).isEqualTo(source);
        assertThat(candidate.target()).isEqualTo(target);
        assertThat(causalIntake.apply(candidate)).isEqualTo(OpenCandidateIntakeStore.Outcome.APPLIED);
        assertThat(jdbc.sql("""
                SELECT processing_state FROM causal_open_candidate_intake WHERE candidate_id=:id
                """)
                        .param("id", candidate.candidateId())
                        .query(String.class)
                        .single())
                .isEqualTo("AWAITING_ENDPOINT_SNAPSHOT");

        assertThat(candidates.apply(changed)).isEqualTo(CandidateOpenHypothesisStore.Outcome.DUPLICATE);
        var stale = proposition(
                UUID.randomUUID(), bindingId, 1, "PENDING_CAUSE_BINDING", source, target, admissible, "c".repeat(64));
        assertThat(candidates.apply(stale)).isEqualTo(CandidateOpenHypothesisStore.Outcome.STALE);
    }

    @Test
    void unresolvedEffectKeepsDirectionAndRetirementPropagates() {
        var bindingId = UUID.randomUUID();
        var sourceMentionId = UUID.randomUUID();
        var sourceEventId = UUID.randomUUID();
        var targetMentionId = UUID.randomUUID();
        var source = endpoint(sourceMentionId, CausalEndpointReference.Kind.EVENT, sourceEventId, "d".repeat(64));
        var target = endpoint(targetMentionId, CausalEndpointReference.Kind.MENTION, null, "e".repeat(64));
        var active = proposition(
                UUID.randomUUID(), bindingId, 1, "PENDING_EFFECT_BINDING", source, target, List.of(), "f".repeat(64));
        candidates.apply(active);
        var candidate = latest(bindingId);
        causalIntake.apply(candidate);

        var retired =
                proposition(UUID.randomUUID(), bindingId, 2, "RETIRED", source, target, List.of(), "f".repeat(64));
        assertThat(candidates.apply(retired)).isEqualTo(CandidateOpenHypothesisStore.Outcome.APPLIED);
        var retiredCandidate = latest(bindingId);
        assertThat(retiredCandidate.source().eventId()).isEqualTo(sourceEventId);
        assertThat(retiredCandidate.target().endpointId()).isEqualTo(targetMentionId);
        assertThat(retiredCandidate.status()).isEqualTo(CandidateOpenHypothesisChanged.Status.RETIRED);
        assertThat(causalIntake.apply(retiredCandidate)).isEqualTo(OpenCandidateIntakeStore.Outcome.APPLIED);
        assertThat(jdbc.sql("""
                SELECT processing_state FROM causal_open_candidate_intake WHERE candidate_id=:id
                """)
                        .param("id", retiredCandidate.candidateId())
                        .query(String.class)
                        .single())
                .isEqualTo("RETIRED");
    }

    @Test
    void standaloneUnknownTypeMentionsReachTheOpenLifecycleThroughSemanticDiscovery() {
        var sourceMention =
                mention("supply shock disrupted shipping", "UNSEEN_SUPPLY_SHOCK", new float[] {1.0f, 0.0f, 0.0f});
        var targetMention = mention(
                "shipping disruption pressured asset prices", "UNSEEN_PRICE_PRESSURE", new float[] {0.98f, 0.02f, 0.0f
                });

        var found = discovery.semantic(targetMention, 10, 0.75);

        assertThat(found.completionCode()).isEqualTo("COMPLETED");
        assertThat(found.auditLimit()).isEqualTo(10);
        assertThat(found.consideredCount()).isGreaterThanOrEqualTo(found.eligibleCount());
        assertThat(found.discoveries()).anySatisfy(candidate -> {
            assertThat(candidate.source().endpointId()).isEqualTo(sourceMention);
            assertThat(candidate.target().endpointId()).isEqualTo(targetMention);
            assertThat(candidate.source().kind()).isEqualTo(CausalEndpointReference.Kind.MENTION);
            assertThat(candidate.target().kind()).isEqualTo(CausalEndpointReference.Kind.MENTION);
            assertThat(candidate.corpusWatermark()).isNotBlank();
        });
        assertThat(found.discoveries()).anySatisfy(candidate -> {
            assertThat(candidate.source().endpointId()).isEqualTo(targetMention);
            assertThat(candidate.target().endpointId()).isEqualTo(sourceMention);
        });
        var runId = UUID.randomUUID();
        assertThat(semanticCandidates.apply(runId, found, 5, 0.75, UUID.randomUUID(), UUID.randomUUID(), Instant.now()))
                .contains(CandidateSemanticHypothesisStore.Outcome.APPLIED);
        assertThat(jdbc.sql("""
                SELECT audit_limit,selection_limit,considered_count,eligible_count,completion_code
                FROM candidate_open_discovery_runs WHERE run_id=:run
                """)
                        .param("run", runId)
                        .query((row, number) -> List.of(
                                row.getInt("audit_limit"),
                                row.getInt("selection_limit"),
                                row.getInt("considered_count"),
                                row.getInt("eligible_count"),
                                row.getString("completion_code")))
                        .single())
                .containsExactly(10, 5, found.consideredCount(), found.eligibleCount(), "COMPLETED");
        var outbound = jdbc.sql("""
                SELECT payload::text FROM outbox_events
                WHERE aggregate_type='CAUSAL_OPEN_CANDIDATE' AND payload->>'discoveryChannel'='SEMANTIC'
                  AND payload->'target'->>'endpointId'=:target ORDER BY created_at DESC LIMIT 1
                """)
                .param("target", targetMention.toString())
                .query(String.class)
                .single();
        var candidate = json.readValue(outbound, CandidateOpenHypothesisChanged.class);
        assertThat(candidate.discoveryChannel()).isEqualTo(CandidateOpenHypothesisChanged.SEMANTIC);
        var snapshot = snapshots.capture(new OpenCandidateHydrationStore.ClaimedCandidate(
                candidate.candidateId(),
                candidate.propositionId(),
                candidate.source(),
                candidate.target(),
                candidate.lifecycleVersion(),
                candidate.discoveryChannel(),
                1));
        assertThat(snapshot.sourceClaimIds()).isEmpty();
        assertThat(snapshot.proposition().content()).contains("may contribute to");
    }

    @Test
    void semanticDiscoveryDoesNotCreateSelfPairsBetweenMentionsOfTheSameCanonicalEvent() {
        var first = mention(
                "Bitcoin climbed after renewed institutional demand", "CRYPTO_RALLY", new float[] {1.0f, 0.0f, 0.0f});
        var second =
                mention("Institutional demand pushed bitcoin higher", "CRYPTO_RALLY", new float[] {0.99f, 0.01f, 0.0f});
        var eventId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO events(id,canonical_type,canonical_constraints,membership_version,lifecycle_status)
                VALUES (:id,'MARKET_MOVEMENT','{}',2,'OCCURRED')
                """).param("id", eventId).update();
        assign(first, eventId, 2);
        assign(second, eventId, 2);

        var found = discovery.semantic(second, 10, 0.75);

        assertThat(found.discoveries())
                .noneMatch(candidate -> eventId.equals(candidate.source().eventId())
                        && eventId.equals(candidate.target().eventId()));
    }

    @Test
    void mappedUnboundEffectUsesImpactDiscoveryWhenCauseAndEffectAreNotSemanticallySimilar() {
        var causeMention = mappedMention(
                "The government introduced a six-month fertilizer export quota",
                "LAW_POLICY_CHANGE",
                "FERTILIZER_EXPORT_QUOTA",
                new float[] {1.0f, 0.0f, 0.0f});
        var effectMention = mappedMention(
                "An agricultural share index fell 3 percent",
                "MARKET_MOVEMENT",
                "AGRICULTURAL_INDEX_DROP",
                new float[] {0.0f, 1.0f, 0.0f});

        assertThat(discovery.semantic(effectMention, 10, 0.75).discoveries())
                .noneMatch(candidate -> candidate.source().endpointId().equals(causeMention)
                        && candidate.target().endpointId().equals(effectMention));

        var found = discovery.impact(
                effectMention,
                10,
                (causeType, effectType) ->
                        "LAW_POLICY_CHANGE".equals(causeType) && "MARKET_MOVEMENT".equals(effectType) ? 0.85 : 0.0);

        assertThat(found.completionCode()).isEqualTo("COMPLETED");
        assertThat(found.discoveries()).anySatisfy(candidate -> {
            assertThat(candidate.source().endpointId()).isEqualTo(causeMention);
            assertThat(candidate.target().endpointId()).isEqualTo(effectMention);
            assertThat(candidate.score()).isEqualTo(0.85);
        });
        var runId = UUID.randomUUID();
        assertThat(semanticCandidates.applyImpact(runId, found, 5, UUID.randomUUID(), UUID.randomUUID(), Instant.now()))
                .contains(CandidateSemanticHypothesisStore.Outcome.APPLIED);
        assertThat(jdbc.sql("""
                SELECT channel FROM candidate_open_discovery_runs WHERE run_id=:run
                """).param("run", runId).query(String.class).single())
                .isEqualTo("IMPACT_EXPOSURE");
        var outbound = jdbc.sql("""
                SELECT payload::text FROM outbox_events
                WHERE aggregate_type='CAUSAL_OPEN_CANDIDATE'
                  AND payload->>'discoveryChannel'='IMPACT_EXPOSURE'
                  AND payload->'source'->>'endpointId'=:source
                  AND payload->'target'->>'endpointId'=:target
                ORDER BY created_at DESC LIMIT 1
                """)
                .param("source", causeMention.toString())
                .param("target", effectMention.toString())
                .query(String.class)
                .single();
        assertThat(json.readValue(outbound, CandidateOpenHypothesisChanged.class)
                        .discoveryChannel())
                .isEqualTo(CandidateOpenHypothesisChanged.IMPACT_EXPOSURE);
    }

    @Test
    void semanticDiscoverySuppressesAnUnclassifiedParaphrasedSpeechShellWhenItsContentMentionExists() {
        var fixture = speechProxyFixture();

        var shellSearch = discovery.semantic(fixture.speech(), 10, 0.75);
        var contentSearch = discovery.semantic(fixture.content(), 10, 0.75);

        assertThat(shellSearch.completionCode()).isEqualTo("SOURCE_SPEECH_PROXY");
        assertThat(shellSearch.discoveries()).isEmpty();
        assertThat(contentSearch.discoveries())
                .noneMatch(candidate -> candidate.source().endpointId().equals(fixture.speech())
                        || candidate.target().endpointId().equals(fixture.speech()));
    }

    @Test
    void extractedClaimWithOneUnboundEndpointWaitsForCanonicalEventBinding() {
        var fixture = sourcePropositionFixture();
        var source = endpoint(
                fixture.sourceMention(),
                CausalEndpointReference.Kind.EVENT,
                fixture.sourceEvent(),
                hash("source-material|" + fixture.sourceMention()));
        var target = endpoint(
                fixture.targetMention(),
                CausalEndpointReference.Kind.MENTION,
                null,
                hash("target-material|" + fixture.targetMention()));
        var binding = UUID.randomUUID();
        var changed = new OpenCausalPropositionChanged(
                UUID.randomUUID(),
                binding,
                fixture.claimId(),
                "PENDING_CAUSE_BINDING",
                source,
                target,
                List.of(),
                hash("proposition|" + fixture.claimId()),
                1,
                UUID.randomUUID(),
                UUID.randomUUID(),
                Instant.parse("2026-11-17T12:00:00Z"),
                OpenCausalPropositionChanged.CURRENT_SCHEMA_VERSION);

        assertThat(candidates.apply(changed)).isEqualTo(CandidateOpenHypothesisStore.Outcome.APPLIED);
        var candidate = latest(binding);
        assertThat(candidate.discoveryChannel()).isEqualTo(CandidateOpenHypothesisChanged.EXPLICIT_PROPOSITION);
        assertThat(causalIntake.apply(candidate)).isEqualTo(OpenCandidateIntakeStore.Outcome.APPLIED);
        jdbc.sql("""
                UPDATE causal_open_candidate_intake SET available_at=TIMESTAMPTZ '1970-01-01 00:00:00Z'
                WHERE candidate_id=:id
                """).param("id", candidate.candidateId()).update();

        var claimedCandidate = hydration
                .claim(Instant.parse("2026-11-17T20:00:01Z"), Duration.ofMinutes(10))
                .orElseThrow();
        assertThat(claimedCandidate.candidateId()).isEqualTo(candidate.candidateId());
        var snapshot = snapshots.capture(claimedCandidate);
        assertThat(snapshot.source().eventId()).isEqualTo(fixture.sourceEvent());
        assertThat(snapshot.target().eventId()).isNull();
        assertThat(snapshot.source().participants()).isEmpty();
        assertThat(snapshot.target().participants())
                .allSatisfy(participant ->
                        assertThat(participant.resolvedEntityId()).isNull());
        assertThat(snapshot.discoveryChannels()).containsExactly(CandidateOpenHypothesisChanged.EXPLICIT_PROPOSITION);
        assertThat(ledger.register(snapshot, Instant.parse("2026-11-17T12:00:01Z"))
                        .outcome())
                .isEqualTo(CausalHypothesisLedger.Outcome.REGISTERED_NEW);
        hydration.complete(claimedCandidate, snapshot.hypothesisId(), Instant.parse("2026-11-17T20:00:01Z"));

        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_open_hypothesis_work
                WHERE hypothesis_id=:hypothesis AND action='ANALYZE'
                """)
                        .param("hypothesis", snapshot.hypothesisId())
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_open_hypothesis_claims
                WHERE hypothesis_id=:hypothesis AND claim_id=:claim
                """)
                        .param("hypothesis", snapshot.hypothesisId())
                        .param("claim", fixture.claimId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
    }

    @Test
    void extractedClaimWithTwoUnboundMentionsWaitsForCanonicalEventBindings() {
        var fixture = sourcePropositionFixture();
        var source = endpoint(
                fixture.sourceMention(),
                CausalEndpointReference.Kind.MENTION,
                null,
                hash("source-open|" + fixture.sourceMention()));
        var target = endpoint(
                fixture.targetMention(),
                CausalEndpointReference.Kind.MENTION,
                null,
                hash("target-open|" + fixture.targetMention()));
        var binding = UUID.randomUUID();
        var changed = new OpenCausalPropositionChanged(
                UUID.randomUUID(),
                binding,
                fixture.claimId(),
                "PENDING_BOTH_BINDING",
                source,
                target,
                List.of(),
                hash("both-open|" + fixture.claimId()),
                1,
                UUID.randomUUID(),
                UUID.randomUUID(),
                Instant.parse("2026-11-21T12:00:00Z"),
                OpenCausalPropositionChanged.CURRENT_SCHEMA_VERSION);

        assertThat(candidates.apply(changed)).isEqualTo(CandidateOpenHypothesisStore.Outcome.APPLIED);
        var candidate = latest(binding);
        assertThat(candidate.source().kind()).isEqualTo(CausalEndpointReference.Kind.MENTION);
        assertThat(candidate.target().kind()).isEqualTo(CausalEndpointReference.Kind.MENTION);
        assertThat(causalIntake.apply(candidate)).isEqualTo(OpenCandidateIntakeStore.Outcome.APPLIED);
        jdbc.sql("""
                UPDATE causal_open_candidate_intake SET available_at=TIMESTAMPTZ '1970-01-01 00:00:00Z'
                WHERE candidate_id=:id
                """).param("id", candidate.candidateId()).update();

        var claimed = hydration
                .claim(Instant.parse("2026-11-21T12:00:01Z"), Duration.ofMinutes(10))
                .orElseThrow();
        var snapshot = snapshots.capture(claimed);

        assertThat(snapshot.source().eventId()).isNull();
        assertThat(snapshot.target().eventId()).isNull();
        assertThat(snapshot.sourceClaimIds()).contains(fixture.claimId());
        assertThat(ledger.register(snapshot, Instant.parse("2026-11-21T12:00:02Z"))
                        .outcome())
                .isEqualTo(CausalHypothesisLedger.Outcome.REGISTERED_NEW);
        hydration.complete(claimed, snapshot.hypothesisId(), Instant.parse("2026-11-21T12:00:03Z"));
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_open_hypothesis_work
                WHERE hypothesis_id=:id AND action='ANALYZE'
                """)
                        .param("id", snapshot.hypothesisId())
                        .query(Long.class)
                        .single())
                .isZero();
    }

    private UUID mention(String statement, String rawType, float[] embedding) {
        return mention(statement, null, rawType, embedding);
    }

    private UUID mappedMention(String statement, String eventType, String rawType, float[] embedding) {
        return mention(statement, eventType, rawType, embedding);
    }

    private UUID mention(String statement, String eventType, String rawType, float[] embedding) {
        var article = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO articles(id,article_key,publisher,canonical_url,title,content,content_fingerprint,
                    language,published_at,processing_state)
                VALUES (:id,:key,'Semantic fixture',:url,'fixture',:content,:fingerprint,'en',now(),'PROCESSING')
                """)
                .param("id", article)
                .param("key", hash("article|" + article))
                .param("url", "https://semantic.test/" + article)
                .param("content", statement)
                .param("fingerprint", hash("content|" + article))
                .update();
        var run = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event_extraction_runs(id,article_id,content_hash,segmenter_version,extractor_version,
                    prompt_version,schema_version,model,mention_count,result)
                VALUES (:id,:article,:hash,'segmenter-v1','extractor-v1','prompt-v1','schema-v1','scripted',1,'{}')
                """)
                .param("id", run)
                .param("article", article)
                .param("hash", hash("run|" + run))
                .update();
        var mention = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event_mentions(id,extraction_run_id,mention_index,event_type,raw_type_label,mention_key,
                    classification_state,statement,modality,arguments,event_time,evidence)
                VALUES (:id,:run,0,:type,:raw,:key,:state,:statement,'OCCURRED','[]','{}',
                    CAST(:evidence AS JSONB))
                """)
                .param("id", mention)
                .param("run", run)
                .param("type", eventType, Types.VARCHAR)
                .param("raw", rawType)
                .param("state", eventType == null ? "UNCLASSIFIED" : "MAPPED")
                .param("key", hash("mention|" + mention))
                .param("statement", statement)
                .param(
                        "evidence",
                        "[{\"text\":\"" + statement + "\",\"startOffset\":0,\"endOffset\":" + statement.length()
                                + ",\"segmentId\":\"P001\"}]")
                .update();
        jdbc.sql("""
                INSERT INTO event_mention_assignment_versions(mention_id,assignment_version,state,event_id,
                    reason_code,policy_version,material_fingerprint,supersedes_version,current)
                VALUES (:mention,1,'UNASSIGNED',NULL,'NO_CANONICAL_EVENT','fixture-v1',:material,NULL,TRUE)
                """)
                .param("mention", mention)
                .param("material", hash("assignment|" + statement))
                .update();
        jdbc.sql("""
                INSERT INTO event_mention_embeddings(id,mention_id,representation_version,representation_hash,
                    representation,provider,model,model_version,dimensions,embedding)
                VALUES (:id,:mention,'representation-v1',:hash,:statement,'scripted','semantic-test','v1',3,
                    CAST(:embedding AS REAL[]))
                """)
                .param("id", UUID.randomUUID())
                .param("mention", mention)
                .param("hash", hash("representation|" + statement))
                .param("statement", statement)
                .param("embedding", "{" + embedding[0] + "," + embedding[1] + "," + embedding[2] + "}")
                .update();
        return mention;
    }

    private void assign(UUID mentionId, UUID eventId, long membershipVersion) {
        jdbc.sql("""
                UPDATE event_mention_assignment_versions SET current=FALSE
                WHERE mention_id=:mention AND current
                """).param("mention", mentionId).update();
        jdbc.sql("""
                INSERT INTO event_mention_assignment_versions(mention_id,assignment_version,state,event_id,
                    reason_code,policy_version,material_fingerprint,supersedes_version,current)
                VALUES (:mention,2,'ASSIGNED',:event,'FIXTURE_ASSIGNMENT','fixture-v1',:material,1,TRUE)
                """)
                .param("mention", mentionId)
                .param("event", eventId)
                .param("material", hash("assignment|" + eventId + "|" + membershipVersion))
                .update();
    }

    private SpeechProxyFixture speechProxyFixture() {
        var article = UUID.randomUUID();
        var speechStatement = "Traders remarked that Brent crude climbed 6 percent to 97 dollars per barrel";
        var contentStatement = "Brent crude rose 6% to $97 a barrel";
        jdbc.sql("""
                INSERT INTO articles(id,article_key,publisher,canonical_url,title,content,content_fingerprint,
                    language,published_at,processing_state)
                VALUES (:id,:key,'Semantic fixture',:url,'speech proxy',:content,:fingerprint,'en',now(),'COMPLETED')
                """)
                .param("id", article)
                .param("key", hash("article|" + article))
                .param("url", "https://semantic.test/" + article)
                .param("content", speechStatement)
                .param("fingerprint", hash("content|" + article))
                .update();
        var run = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event_extraction_runs(id,article_id,content_hash,segmenter_version,extractor_version,
                    prompt_version,schema_version,model,mention_count,result)
                VALUES (:id,:article,:hash,'segmenter-v1','extractor-v1','prompt-v11','schema-v8','scripted',2,'{}')
                """)
                .param("id", run)
                .param("article", article)
                .param("hash", hash("run|" + run))
                .update();
        var speech = semanticMention(run, 0, "PUBLIC_STATEMENT", "TRADER_REMARK", speechStatement);
        jdbc.sql("""
                UPDATE event_mentions SET event_type=NULL,classification_state='UNCLASSIFIED' WHERE id=:id
                """).param("id", speech).update();
        var content = semanticMention(run, 1, "MARKET_MOVEMENT", "BRENT_PRICE_RISE", contentStatement);
        return new SpeechProxyFixture(speech, content);
    }

    private UUID semanticMention(UUID run, int index, String type, String rawType, String statement) {
        var mention = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event_mentions(id,extraction_run_id,mention_index,event_type,raw_type_label,mention_key,
                    classification_state,statement,modality,arguments,event_time,evidence)
                VALUES (:id,:run,:index,:type,:raw,:key,'MAPPED',:statement,'OCCURRED','[]','{}',
                    CAST(:evidence AS JSONB))
                """)
                .param("id", mention)
                .param("run", run)
                .param("index", index)
                .param("type", type)
                .param("raw", rawType)
                .param("key", hash("mention|" + mention))
                .param("statement", statement)
                .param(
                        "evidence",
                        "[{\"text\":\"" + statement + "\",\"startOffset\":0,\"endOffset\":" + statement.length()
                                + ",\"segmentId\":\"P001\"}]")
                .update();
        jdbc.sql("""
                INSERT INTO event_mention_assignment_versions(mention_id,assignment_version,state,event_id,
                    reason_code,policy_version,material_fingerprint,supersedes_version,current)
                VALUES (:mention,1,'UNASSIGNED',NULL,'NO_CANONICAL_EVENT','fixture-v1',:material,NULL,TRUE)
                """)
                .param("mention", mention)
                .param("material", hash("assignment|" + statement))
                .update();
        jdbc.sql("""
                INSERT INTO event_mention_embeddings(id,mention_id,representation_version,representation_hash,
                    representation,provider,model,model_version,dimensions,embedding)
                VALUES (:id,:mention,'representation-v1',:hash,:statement,'scripted','semantic-test','v1',3,
                    CAST('{1.0,0.0,0.0}' AS REAL[]))
                """)
                .param("id", UUID.randomUUID())
                .param("mention", mention)
                .param("hash", hash("representation|" + statement))
                .param("statement", statement)
                .update();
        return mention;
    }

    private PropositionFixture sourcePropositionFixture() {
        var article = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO articles(id,article_key,publisher,canonical_url,title,content,content_fingerprint,
                    language,published_at,processing_state)
                VALUES (:id,:key,'Proposition fixture',:url,'B02 proposition',:content,:fingerprint,
                    'en',now(),'COMPLETED')
                """)
                .param("id", article)
                .param("key", hash("article|" + article))
                .param("url", "https://proposition.test/" + article)
                .param("content", "Saudi Arabia announced a production cut and Brent crude rose")
                .param("fingerprint", hash("content|" + article))
                .update();
        var run = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event_extraction_runs(id,article_id,content_hash,segmenter_version,extractor_version,
                    prompt_version,schema_version,model,mention_count,result)
                VALUES (:id,:article,:hash,'segmenter-v1','extractor-v1','prompt-v11','schema-v8','scripted',2,'{}')
                """)
                .param("id", run)
                .param("article", article)
                .param("hash", hash("run|" + run))
                .update();
        var source = sourceMention(
                run, 0, "PRODUCTION_CUT_ANNOUNCEMENT", "Saudi Arabia announced a surprise production cut", "[]");
        var target = sourceMention(
                run,
                1,
                "PRICE_INCREASE",
                "Brent crude rose 6% to $97 a barrel",
                "[{\"rawRoleLabel\":\"ASSET\",\"value\":\"Brent crude\",\"segmentId\":\"P001\"}]");
        var claim = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event_relation_claims(id,extraction_run_id,claim_index,cause_mention_id,
                    effect_mention_id,kind,cue,attribution,attributed_to,hedged,negated,mechanism,evidence,
                    contract_version,author_presents_as_explanation,polarity,extractor_contract_version)
                VALUES (:id,:run,0,:source,:target,NULL,'after','AUTHOR',NULL,FALSE,FALSE,NULL,
                    '[{\"segmentId\":\"P001\",\"quote\":\"production cut raised Brent\"}]',
                    2,TRUE,'SUPPORTS','semantic-proposition-v2')
                """)
                .param("id", claim)
                .param("run", run)
                .param("source", source)
                .param("target", target)
                .update();
        var sourceEvent = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO events(id,canonical_type,canonical_constraints,membership_version,lifecycle_status)
                VALUES (:id,'OTHER','{}'::jsonb,1,'OCCURRED')
                """).param("id", sourceEvent).update();
        return new PropositionFixture(claim, source, target, sourceEvent);
    }

    private UUID sourceMention(UUID run, int index, String rawType, String statement, String arguments) {
        var mention = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event_mentions(id,extraction_run_id,mention_index,event_type,raw_type_label,mention_key,
                    classification_state,statement,modality,arguments,event_time,evidence)
                VALUES (:id,:run,:index,NULL,:raw,:key,'UNCLASSIFIED',:statement,'OCCURRED',
                    CAST(:arguments AS JSONB),
                    '{\"kind\":\"UNKNOWN\",\"granularity\":\"UNKNOWN\",\"expression\":null,\"start\":null,\"end\":null}',
                    CAST(:evidence AS JSONB))
                """)
                .param("id", mention)
                .param("run", run)
                .param("index", index)
                .param("raw", rawType)
                .param("key", hash("mention|" + mention))
                .param("statement", statement)
                .param("arguments", arguments)
                .param(
                        "evidence",
                        "[{\"text\":\"" + statement + "\",\"startOffset\":0,\"endOffset\":" + statement.length()
                                + ",\"segmentId\":\"P001\"}]")
                .update();
        return mention;
    }

    private static String hash(String value) {
        return ValidationFingerprint.sha256(value);
    }

    private CandidateOpenHypothesisChanged latest(UUID bindingId) {
        var payload = jdbc.sql("""
                SELECT payload::text FROM outbox_events
                WHERE aggregate_type='CAUSAL_OPEN_CANDIDATE'
                  AND payload->>'bindingId'=:binding
                ORDER BY aggregate_version DESC LIMIT 1
                """)
                .param("binding", bindingId.toString())
                .query(String.class)
                .single();
        return json.readValue(payload, CandidateOpenHypothesisChanged.class);
    }

    private static OpenCausalPropositionChanged proposition(
            UUID messageId,
            UUID bindingId,
            long version,
            String status,
            CausalEndpointReference source,
            CausalEndpointReference target,
            List<UUID> admissible,
            String fingerprint) {
        return new OpenCausalPropositionChanged(
                messageId,
                bindingId,
                UUID.randomUUID(),
                status,
                source,
                target,
                admissible,
                fingerprint,
                version,
                UUID.randomUUID(),
                UUID.randomUUID(),
                Instant.parse("2026-11-16T12:00:00Z").plusSeconds(version),
                OpenCausalPropositionChanged.CURRENT_SCHEMA_VERSION);
    }

    private static CausalEndpointReference endpoint(
            UUID mentionId, CausalEndpointReference.Kind kind, UUID eventId, String fingerprint) {
        return new CausalEndpointReference(mentionId, kind, List.of(mentionId), eventId, 1, fingerprint);
    }

    private record StoredCandidate(
            UUID sourceEndpointId,
            String sourceKind,
            UUID sourceEventId,
            UUID targetEventId,
            List<UUID> admissible,
            String state) {}

    private record PropositionFixture(UUID claimId, UUID sourceMention, UUID targetMention, UUID sourceEvent) {}

    private record SpeechProxyFixture(UUID speech, UUID content) {}
}
