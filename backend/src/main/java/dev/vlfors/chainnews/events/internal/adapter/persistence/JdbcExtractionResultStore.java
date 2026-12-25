package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.classification.EventMentionDraftClassifier;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractionResult;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaim;
import dev.vlfors.chainnews.events.internal.application.event.EventMentionResolutionRequested;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionResolutionRequestPublisher;
import dev.vlfors.chainnews.events.internal.application.port.EventResolutionWriter;
import dev.vlfors.chainnews.events.internal.application.port.ExtractionResultStore;
import dev.vlfors.chainnews.events.internal.application.port.PropositionBindingLedger;
import dev.vlfors.chainnews.events.internal.adapter.observability.ModelUsageTelemetry;
import dev.vlfors.chainnews.events.internal.adapter.observability.RelationClaimTelemetry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Types;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Repository
public class JdbcExtractionResultStore implements ExtractionResultStore {

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final EventMentionResolutionRequestPublisher resolutionRequests;
    private final Clock clock;
    private static final Logger log = LoggerFactory.getLogger(JdbcExtractionResultStore.class);

    private final EventResolutionWriter resolutionWriter;
    private final PropositionBindingLedger propositionBindings;
    private final RelationClaimTelemetry telemetry;
    private final ModelUsageTelemetry usageTelemetry;

    @Autowired
    public JdbcExtractionResultStore(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            EventMentionResolutionRequestPublisher resolutionRequests,
            Clock clock,
            EventResolutionWriter resolutionWriter,
            PropositionBindingLedger propositionBindings,
            RelationClaimTelemetry telemetry,
            ModelUsageTelemetry usageTelemetry) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.resolutionRequests = resolutionRequests;
        this.clock = clock;
        this.resolutionWriter = resolutionWriter;
        this.propositionBindings = Objects.requireNonNull(propositionBindings);
        this.telemetry = telemetry;
        this.usageTelemetry = usageTelemetry;
    }

    public JdbcExtractionResultStore(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            EventMentionResolutionRequestPublisher resolutionRequests,
            Clock clock,
            EventResolutionWriter resolutionWriter,
            RelationClaimTelemetry telemetry,
            ModelUsageTelemetry usageTelemetry) {
        this(
                jdbcClient,
                objectMapper,
                resolutionRequests,
                clock,
                resolutionWriter,
                new JdbcPropositionBindingLedger(jdbcClient, objectMapper, clock),
                telemetry,
                usageTelemetry);
    }

    public JdbcExtractionResultStore(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            EventMentionResolutionRequestPublisher resolutionRequests,
            Clock clock,
            EventResolutionWriter resolutionWriter,
            RelationClaimTelemetry telemetry) {
        this(
                jdbcClient,
                objectMapper,
                resolutionRequests,
                clock,
                resolutionWriter,
                telemetry,
                ModelUsageTelemetry.detached());
    }

    /** Convenience constructor retained for focused adapter tests. */
    public JdbcExtractionResultStore(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this(jdbcClient, objectMapper, ignored -> {}, Clock.systemUTC(), null, RelationClaimTelemetry.detached());
    }

    @Override
    @Transactional
    public UUID save(UUID requestedRunId, ExtractionResult result) {
        Objects.requireNonNull(requestedRunId, "requestedRunId must not be null");
        Objects.requireNonNull(result, "result must not be null");

        var insertedRunId = jdbcClient
                .sql("""
                        INSERT INTO event_extraction_runs (
                            id,
                            article_id,
                            content_hash,
                            segmenter_version,
                            extractor_version,
                            prompt_version,
                            schema_version,
                            model,
                            mention_count,
                            result,
                            input_tokens,
                            output_tokens,
                            cached_input_tokens,
                            model_calls
                        )
                        VALUES (
                            :id,
                            :articleId,
                            :contentHash,
                            :segmenterVersion,
                            :extractorVersion,
                            :promptVersion,
                            :schemaVersion,
                            :model,
                            :mentionCount,
                            CAST(:result AS JSONB),
                            :inputTokens,
                            :outputTokens,
                            :cachedInputTokens,
                            :modelCalls
                        )
                        ON CONFLICT (
                            article_id,
                            content_hash,
                            segmenter_version,
                            extractor_version,
                            prompt_version,
                            schema_version,
                            model
                        ) DO NOTHING
                        RETURNING id
                        """)
                .param("id", requestedRunId)
                .param(
                        "inputTokens",
                        result.tokenUsage() == null ? null : result.tokenUsage().inputTokens(),
                        Types.INTEGER)
                .param(
                        "outputTokens",
                        result.tokenUsage() == null ? null : result.tokenUsage().outputTokens(),
                        Types.INTEGER)
                .param(
                        "cachedInputTokens",
                        result.tokenUsage() == null ? null : result.tokenUsage().cachedInputTokens(),
                        Types.INTEGER)
                .param("modelCalls", result.modelCalls())
                .param("articleId", result.articleId())
                .param("contentHash", result.contentHash())
                .param("segmenterVersion", result.segmenterVersion())
                .param("extractorVersion", result.extractorVersion())
                .param("promptVersion", result.promptVersion())
                .param("schemaVersion", result.schemaVersion())
                .param("model", result.model())
                .param("mentionCount", result.mentions().size())
                .param("result", json(result))
                .query(UUID.class)
                .optional();

        if (insertedRunId.isEmpty()) {
            var existingRunId = existingRunId(result);
            initializePropositionBindings(existingRunId);
            return existingRunId;
        }

        var mentionIds = new ArrayList<UUID>(result.mentions().size());
        for (int index = 0; index < result.mentions().size(); index++) {
            var mentionId = saveMention(requestedRunId, index, result.mentions().get(index));
            mentionIds.add(mentionId);
            resolutionRequests.publish(new EventMentionResolutionRequested(
                    UUID.randomUUID(),
                    requestedRunId,
                    clock.instant(),
                    EventMentionResolutionRequested.CURRENT_SCHEMA_VERSION,
                    mentionId,
                    requestedRunId,
                    result.articleId()));
        }
        // Same transaction as the mentions: a run is stored with all of its claims or not at all.
        for (int index = 0; index < result.relationClaims().size(); index++) {
            saveRelationClaim(requestedRunId, index, result.relationClaims().get(index), mentionIds);
        }
        initializePropositionBindings(requestedRunId);
        telemetry.extracted(result.relationClaims(), result.rejectedRelationClaims());
        usageTelemetry.recorded(ModelUsageTelemetry.EXTRACTION, result.tokenUsage(), result.modelCalls());
        // Codes and counts only: quotes never reach the logs.
        log.info(
                "extraction stored articleId={} runId={} mentions={} rejectedMentions={} claimsExplicit={} "
                        + "claimsImplied={} claimsRejected={}",
                result.articleId(),
                requestedRunId,
                result.mentions().size(),
                result.rejectedMentions().size(),
                result.relationClaims().stream()
                        .filter(claim -> claim.kind() == RelationClaim.Kind.EXPLICIT)
                        .count(),
                result.relationClaims().stream()
                        .filter(claim -> claim.contractVersion() == RelationClaim.PROPOSITION_CONTRACT
                                ? claim.positiveProposition()
                                : claim.kind() == RelationClaim.Kind.IMPLIED)
                        .count(),
                result.rejectedRelationClaims().size());
        return requestedRunId;
    }

    /** Every persisted v2 proposition starts with a current binding, even when both endpoints are retain-only. */
    private void initializePropositionBindings(UUID runId) {
        var endpointMentions =
                jdbcClient.sql("""
                        SELECT DISTINCT claim.cause_mention_id
                        FROM event_relation_claims claim
                        WHERE claim.extraction_run_id = :runId
                          AND claim.contract_version = 2
                        ORDER BY claim.cause_mention_id
                        """).param("runId", runId).query(UUID.class).list();
        endpointMentions.forEach(mentionId -> propositionBindings.refreshForMention(mentionId, runId, runId));
    }

    private void saveRelationClaim(UUID runId, int index, RelationClaim claim, List<UUID> mentionIds) {
        var claimId = UUID.randomUUID();
        var causeMentionId = mentionIds.get(claim.causeMentionIndex());
        var effectMentionId = mentionIds.get(claim.effectMentionIndex());
        jdbcClient
                .sql("""
                        INSERT INTO event_relation_claims (
                            id,
                            extraction_run_id,
                            claim_index,
                            cause_mention_id,
                            effect_mention_id,
                            kind,
                            cue,
                            attribution,
                            attributed_to,
                            hedged,
                            negated,
                            mechanism,
                            evidence,
                            contract_version,
                            author_presents_as_explanation,
                            polarity,
                            extractor_contract_version
                        )
                        VALUES (
                            :id,
                            :runId,
                            :claimIndex,
                            :causeMentionId,
                            :effectMentionId,
                            :kind,
                            :cue,
                            :attribution,
                            :attributedTo,
                            :hedged,
                            :negated,
                            :mechanism,
                            CAST(:evidence AS JSONB),
                            :contractVersion,
                            :authorPresents,
                            :polarity,
                            :extractorContract
                        )
                        """)
                .param("id", claimId)
                .param("runId", runId)
                .param("claimIndex", index)
                .param("causeMentionId", causeMentionId)
                .param("effectMentionId", effectMentionId)
                .param("kind", claim.kind() == null ? null : claim.kind().name(), Types.VARCHAR)
                .param("cue", claim.cue(), Types.VARCHAR)
                .param("attribution", claim.attribution().name())
                .param("attributedTo", claim.attributedTo(), Types.VARCHAR)
                .param("hedged", claim.hedged())
                .param("negated", claim.negated())
                .param("mechanism", claim.mechanism(), Types.VARCHAR)
                .param("evidence", claimEvidence(runId, claim.evidence()))
                .param("contractVersion", claim.contractVersion())
                .param("authorPresents", claim.authorPresentsAsExplanation(), Types.BOOLEAN)
                .param(
                        "polarity",
                        claim.polarity() == null ? null : claim.polarity().name(),
                        Types.VARCHAR)
                .param("extractorContract", claim.extractorContractVersion(), Types.VARCHAR)
                .update();
        if (claim.contractVersion() == RelationClaim.PROPOSITION_CONTRACT) {
            savePropositionEndpoint(claimId, "CAUSE", causeMentionId, claim);
            savePropositionEndpoint(claimId, "EFFECT", effectMentionId, claim);
        }
    }

    private void savePropositionEndpoint(UUID propositionId, String side, UUID mentionId, RelationClaim claim) {
        var endpointKey = hash(propositionId + "|" + side + "|" + mentionId);
        var fingerprint = hash(endpointKey + "|" + json(claim.evidence()));
        jdbcClient
                .sql("""
                        INSERT INTO event_relation_proposition_endpoints (
                            proposition_id, side, endpoint_version, mention_id, endpoint_key,
                            source_evidence, unresolved_reason, material_fingerprint,
                            supersedes_version, current
                        ) VALUES (
                            :propositionId, :side, 1, :mentionId, :endpointKey,
                            CAST(:evidence AS JSONB), NULL, :fingerprint, NULL, TRUE
                        )
                        """)
                .param("propositionId", propositionId)
                .param("side", side)
                .param("mentionId", mentionId)
                .param("endpointKey", endpointKey)
                .param("evidence", json(claim.evidence()))
                .param("fingerprint", fingerprint)
                .update();
    }

    @Override
    @Transactional
    public void recordSupersession(UUID supersededRunId, UUID supersedingRunId, UUID requestEventId) {
        var inserted = jdbcClient
                .sql("""
                        INSERT INTO event_extraction_run_supersessions (
                            superseded_run_id,
                            superseding_run_id,
                            request_event_id
                        )
                        VALUES (:supersededRunId, :supersedingRunId, :requestEventId)
                        ON CONFLICT DO NOTHING
                        """)
                .param("supersededRunId", supersededRunId)
                .param("supersedingRunId", supersedingRunId)
                .param("requestEventId", requestEventId)
                .update();
        if (inserted == 1 && resolutionWriter != null) {
            // Only the latest run of an article belongs to Events: detaching the replaced mentions
            // also drops the relation-claim links built from them.
            resolutionWriter.detachRun(supersededRunId, requestEventId);
        }
    }

    private UUID existingRunId(ExtractionResult result) {
        return jdbcClient
                .sql("""
                        SELECT id
                        FROM event_extraction_runs
                        WHERE article_id = :articleId
                          AND content_hash = :contentHash
                          AND segmenter_version = :segmenterVersion
                          AND extractor_version = :extractorVersion
                          AND prompt_version = :promptVersion
                          AND schema_version = :schemaVersion
                          AND model = :model
                        """)
                .param("articleId", result.articleId())
                .param("contentHash", result.contentHash())
                .param("segmenterVersion", result.segmenterVersion())
                .param("extractorVersion", result.extractorVersion())
                .param("promptVersion", result.promptVersion())
                .param("schemaVersion", result.schemaVersion())
                .param("model", result.model())
                .query(UUID.class)
                .single();
    }

    private UUID saveMention(UUID runId, int index, EventMention mention) {
        var mentionId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_mentions (
                            id,
                            extraction_run_id,
                            mention_index,
                            event_type,
                            statement,
                            modality,
                            trigger,
                            arguments,
                            event_time,
                            evidence,
                            raw_type_label,
                            mention_key,
                            classification_state
                        )
                        VALUES (
                            :id,
                            :runId,
                            :mentionIndex,
                            :eventType,
                            :statement,
                            :modality,
                            CAST(:trigger AS JSONB),
                            CAST(:arguments AS JSONB),
                            CAST(:eventTime AS JSONB),
                            CAST(:evidence AS JSONB),
                            :rawTypeLabel,
                            :mentionKey,
                            :classificationState
                        )
                        """)
                .param("id", mentionId)
                .param("runId", runId)
                .param("mentionIndex", index)
                .param(
                        "eventType",
                        mention.type() == null ? null : mention.type().name(),
                        Types.VARCHAR)
                .param("statement", mention.statement())
                .param("modality", mention.modality().name())
                .param("trigger", mention.trigger() == null ? null : json(mention.trigger()), Types.VARCHAR)
                .param("arguments", json(mention.arguments()))
                .param("eventTime", json(mention.time()))
                .param("evidence", json(mention.evidence()))
                .param("rawTypeLabel", mention.rawTypeLabel())
                .param("mentionKey", mentionKey(index, mention))
                .param("classificationState", mention.classified() ? "MAPPED" : "UNCLASSIFIED")
                .update();
        saveInitialClassification(mentionId, mention);
        return mentionId;
    }

    private void saveInitialClassification(UUID mentionId, EventMention mention) {
        var mapped = mention.type() == null ? null : mention.type().name();
        var intakePolicy = "event-classification-intake-v1";
        var intakeFingerprint = hash(mention.rawTypeLabel() + "|UNCLASSIFIED|-|" + intakePolicy);
        jdbcClient
                .sql("""
                        INSERT INTO event_mention_classification_versions (
                            mention_id, version, raw_type_label, mapped_event_type, state, reason_code,
                            policy_version, material_fingerprint, supersedes_version, current
                        ) VALUES (
                            :mentionId, 1, :rawTypeLabel, NULL, 'UNCLASSIFIED', 'EXTRACTION_RETAINED',
                            :policy, :fingerprint, NULL, :current
                        )
                        """)
                .param("mentionId", mentionId)
                .param("rawTypeLabel", mention.rawTypeLabel())
                .param("policy", intakePolicy)
                .param("fingerprint", intakeFingerprint)
                .param("current", !mention.classified())
                .update();
        if (mention.classified()) {
            var classificationPolicy = EventMentionDraftClassifier.VERSION;
            var classificationFingerprint =
                    hash(mention.rawTypeLabel() + "|MAPPED|" + mapped + "|" + classificationPolicy);
            jdbcClient
                    .sql("""
                            INSERT INTO event_mention_classification_versions (
                                mention_id, version, raw_type_label, mapped_event_type, state, reason_code,
                                policy_version, material_fingerprint, supersedes_version, current
                            ) VALUES (
                                :mentionId, 2, :rawTypeLabel, :mappedType, 'MAPPED', 'DETERMINISTIC_LABEL_MAPPING',
                                :policy, :fingerprint, 1, TRUE
                            )
                            """)
                    .param("mentionId", mentionId)
                    .param("rawTypeLabel", mention.rawTypeLabel())
                    .param("mappedType", mapped)
                    .param("policy", classificationPolicy)
                    .param("fingerprint", classificationFingerprint)
                    .update();
        }
    }

    /** Adds exact source offsets to the bounded quote before it becomes reviewer evidence. */
    private String claimEvidence(UUID runId, List<RelationClaim.Evidence> evidence) {
        var content =
                jdbcClient.sql("""
                SELECT article.content FROM event_extraction_runs run
                JOIN articles article ON article.id = run.article_id
                WHERE run.id = :runId
                """).param("runId", runId).query(String.class).single();
        var values = evidence.stream()
                .map(item -> {
                    var value = new LinkedHashMap<String, Object>();
                    value.put("segmentId", item.segmentId());
                    value.put("quote", item.quote());
                    var start = content.indexOf(item.quote());
                    if (start >= 0) {
                        value.put("startOffset", start);
                        value.put("endOffset", start + item.quote().length());
                    }
                    return value;
                })
                .toList();
        return json(values);
    }

    private String mentionKey(int mentionIndex, EventMention mention) {
        return hash("source-mention-key-v2|" + mention.articleId() + "|" + mention.contentHash()
                + "|" + mentionIndex + "|"
                + mention.statement() + "|" + json(mention.evidence()));
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String json(Object value) {
        return objectMapper.valueToTree(value).toString();
    }
}
