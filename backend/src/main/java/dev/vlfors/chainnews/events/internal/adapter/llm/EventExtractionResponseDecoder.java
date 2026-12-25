package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EpisodeReferenceDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.CoverageLedgerEntryDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReferenceDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractedArticleDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTimeDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaimDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.extraction.TriggerDraft;
import org.springframework.stereotype.Component;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Converts a schema-valid, provider-neutral LLM response into application
 * drafts.
 */
@Component
public final class EventExtractionResponseDecoder {

    private final EventExtractionJsonSchemaValidator schemaValidator;
    private final ObjectReader treeReader;
    private final ObjectMapper objectMapper;

    public EventExtractionResponseDecoder(
            EventExtractionJsonSchemaValidator schemaValidator, ObjectMapper objectMapper) {
        this.schemaValidator = Objects.requireNonNull(schemaValidator, "schemaValidator must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.treeReader = objectMapper.reader().with(StreamReadFeature.STRICT_DUPLICATE_DETECTION);
    }

    /**
     * Validates the complete response before decoding any event mention.
     *
     * @param rawResponse untrusted text returned by an LLM
     * @return an immutable list of unvalidated application drafts
     */
    public ExtractedArticleDraft decode(String rawResponse) {
        schemaValidator.validate(rawResponse);
        JsonNode response;
        try {
            response = treeReader.readTree(rawResponse);
        } catch (RuntimeException exception) {
            throw new EventExtractionResponseDecodingException();
        }
        var decodedMentions = new ArrayList<DecodedMention>();
        for (var item : response.path("eventMentions")) {
            if (!item.isObject()) continue;
            try {
                decodedMentions.add(
                        new DecodedMention(text(item, "key"), toMentionDraft(item), item.get("episodeReference")));
            } catch (RuntimeException ignored) {
                // Element-level trust boundary: a malformed neighbour cannot erase valid mentions.
            }
        }
        var mentions = decodedMentions.stream().map(DecodedMention::draft).toList();
        var draftIndexByKey = draftIndexByKey(decodedMentions);
        var references = new ArrayList<EpisodeReferenceDraft>();
        for (int index = 0; index < decodedMentions.size(); index++) {
            var mention = decodedMentions.get(index);
            if (mention.reference() == null || mention.reference().isNull()) continue;
            var anchorKey = text(mention.reference(), "anchorKey");
            var anchorIndex = anchorKey == null || !draftIndexByKey.containsKey(mention.key())
                    ? null
                    : draftIndexByKey.get(anchorKey);
            // Invalid proposals stay visible as proposals so they cannot become independent anchors.
            references.add(new EpisodeReferenceDraft(
                    index,
                    anchorIndex == null ? -1 : anchorIndex,
                    text(mention.reference(), "referenceQuote"),
                    text(mention.reference(), "anchorQuote")));
        }
        var claims = new ArrayList<RelationClaimDraft>();
        var relationClaims = response.get("relationClaims");
        if (relationClaims != null && relationClaims.isArray()) {
            for (var claim : relationClaims) claims.add(toClaimDraft(claim, draftIndexByKey));
        }
        var coverageLedger = new ArrayList<CoverageLedgerEntryDraft>();
        var ledger = response.get("coverageLedger");
        if (ledger != null && ledger.isArray()) {
            for (var item : ledger) {
                coverageLedger.add(
                        item != null && item.isObject()
                                ? new CoverageLedgerEntryDraft(
                                        text(item, "segmentId"),
                                        textList(item.get("eventKeys")),
                                        textList(item.get("ignoredClaims")))
                                : new CoverageLedgerEntryDraft(null, null, null));
            }
        }
        return new ExtractedArticleDraft(mentions, claims, null, coverageLedger, references);
    }

    /**
     * REL-77: claims from the proposition pass. Mention keys are the caller's {@code M1}… indexes.
     * A malformed claim becomes a rejectable draft. Non-JSON fails the pass.
     */
    public List<RelationClaimDraft> decodeClaims(String rawResponse, Map<String, Integer> draftIndexByKey) {
        JsonNode root;
        try {
            root = objectMapper.readTree(rawResponse);
        } catch (RuntimeException exception) {
            throw new EventExtractionResponseDecodingException();
        }
        var claims = root == null ? null : root.get("relationClaims");
        if (claims == null || !claims.isArray()) throw new EventExtractionResponseDecodingException();
        var result = new ArrayList<RelationClaimDraft>();
        for (var claim : claims) {
            result.add(
                    claim != null && claim.isObject()
                            ? toClaimDraft(claim, draftIndexByKey)
                            : new RelationClaimDraft(
                                    null, null, null, null, null, null, null, null, null, null, null, List.of(), null,
                                    null));
        }
        return result;
    }

    /** A key used by more than one mention resolves to nothing, so claims using it are rejected. */
    private static Map<String, Integer> draftIndexByKey(List<DecodedMention> mentions) {
        var result = new HashMap<String, Integer>();
        var duplicates = new HashSet<String>();
        for (var index = 0; index < mentions.size(); index++) {
            var key = mentions.get(index).key();
            if (key != null && result.putIfAbsent(key, index) != null) {
                duplicates.add(key);
            }
        }
        duplicates.forEach(result::remove);
        return result;
    }

    /**
     * Claims are read field by field from loosely typed JSON: the schema only requires objects, so a
     * malformed claim becomes a draft that the application rejects instead of failing the response.
     */
    private static RelationClaimDraft toClaimDraft(JsonNode claim, Map<String, Integer> draftIndexByKey) {
        var causeKey = text(claim, "causeKey");
        var effectKey = text(claim, "effectKey");
        var evidence = new ArrayList<RelationClaimDraft.RelationClaimEvidenceDraft>();
        var evidenceNode = claim.get("evidence");
        if (evidenceNode != null && evidenceNode.isArray()) {
            for (var item : evidenceNode) {
                evidence.add(new RelationClaimDraft.RelationClaimEvidenceDraft(
                        text(item, "segmentId"), text(item, "quote")));
            }
        }
        return new RelationClaimDraft(
                causeKey,
                effectKey,
                causeKey == null ? null : draftIndexByKey.get(causeKey),
                effectKey == null ? null : draftIndexByKey.get(effectKey),
                text(claim, "kind"),
                text(claim, "cue"),
                text(claim, "attribution"),
                text(claim, "attributedTo"),
                bool(claim, "hedged"),
                bool(claim, "negated"),
                text(claim, "mechanism"),
                evidence,
                bool(claim, "authorPresentsAsExplanation"),
                text(claim, "polarity"));
    }

    private static String text(JsonNode node, String field) {
        var value = node == null ? null : node.get(field);
        return value != null && value.isString() ? value.asString() : null;
    }

    private static Boolean bool(JsonNode node, String field) {
        var value = node == null ? null : node.get(field);
        return value != null && value.isBoolean() ? value.asBoolean() : null;
    }

    private static List<String> textList(JsonNode node) {
        if (node == null || !node.isArray()) return null;
        var values = new ArrayList<String>();
        for (var item : node) {
            if (item == null || !item.isString()) return null;
            values.add(item.asString());
        }
        return values;
    }

    private static EventMentionDraft toMentionDraft(JsonNode mention) {
        var rawTypeLabel = firstText(mention, "rawTypeLabel", "type");
        var canonicalType = enumValue(EventType.class, text(mention, "canonicalType"));
        var arguments = new ArrayList<EventArgumentDraft>();
        var argumentNodes = mention.get("arguments");
        if (argumentNodes != null && argumentNodes.isArray()) {
            for (var argument : argumentNodes) {
                var rawRoleLabel = firstText(argument, "rawRoleLabel", "role");
                arguments.add(new EventArgumentDraft(
                        enumValue(EventArgumentRole.class, text(argument, "canonicalRole")),
                        text(argument, "value"),
                        text(argument, "segmentId"),
                        rawRoleLabel));
            }
        }
        var evidence = new ArrayList<EvidenceReferenceDraft>();
        var evidenceNodes = mention.get("evidence");
        if (evidenceNodes != null && evidenceNodes.isArray()) {
            for (var item : evidenceNodes) evidence.add(new EvidenceReferenceDraft(text(item, "segmentId")));
        }
        var triggerNode = mention.get("trigger");
        var trigger = triggerNode != null && triggerNode.isObject()
                ? new TriggerDraft(text(triggerNode, "text"), text(triggerNode, "segmentId"))
                : null;
        return new EventMentionDraft(
                canonicalType,
                text(mention, "statement"),
                enumValue(EventModality.class, text(mention, "modality")),
                trigger,
                arguments,
                toTimeDraft(mention.get("time")),
                evidence,
                rawTypeLabel);
    }

    private static MentionedTimeDraft toTimeDraft(JsonNode time) {
        var kind = enumValue(EventTimeKind.class, text(time, "kind"));
        var granularity = enumValue(TimeGranularity.class, text(time, "granularity"));
        var start = text(time, "start");
        var end = text(time, "end");
        if (kind == EventTimeKind.UNKNOWN && granularity == TimeGranularity.UNKNOWN && start == null && end == null) {
            // Model output may echo an unresolvable time phrase beside an explicit UNKNOWN.
            return MentionedTimeDraft.unknown();
        }
        return new MentionedTimeDraft(text(time, "expression"), kind, granularity, start, end, text(time, "segmentId"));
    }

    private static String firstText(JsonNode node, String first, String second) {
        var value = text(node, first);
        return value == null ? text(node, second) : value;
    }

    private static <T extends Enum<T>> T enumValue(Class<T> type, String value) {
        if (value == null) return null;
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private record DecodedMention(String key, EventMentionDraft draft, JsonNode reference) {}
}
