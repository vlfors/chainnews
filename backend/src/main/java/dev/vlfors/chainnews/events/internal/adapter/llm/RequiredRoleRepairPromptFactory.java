package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegment;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairRequest;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/**
 * Builds versioned messages for the single required-role repair call.
 *
 * <p>The article is serialized exactly as for the first extraction call, so
 * repair sees the same versioned segments. The previous response and the
 * requests are added as separate JSON properties.</p>
 */
@Component
public final class RequiredRoleRepairPromptFactory {

    public static final String PROMPT_VERSION = "required-role-repair-prompt-v1";

    private static final String SYSTEM_INSTRUCTION_RESOURCE =
            "prompts/event-extraction/required-role-repair/v1/system.md";

    private final ObjectMapper objectMapper;
    private final EventExtractionPromptFactory extractionPromptFactory;
    private final String systemInstruction;

    public RequiredRoleRepairPromptFactory(
            ObjectMapper objectMapper, EventExtractionPromptFactory extractionPromptFactory) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.extractionPromptFactory =
                Objects.requireNonNull(extractionPromptFactory, "extractionPromptFactory must not be null");
        this.systemInstruction = loadSystemInstruction();
    }

    public EventExtractionPrompt create(
            ArticleForExtraction article,
            List<ArticleSegment> segments,
            List<EventMentionDraft> extracted,
            List<RequiredRoleRepairRequest> requests) {
        Objects.requireNonNull(extracted, "extracted must not be null");
        Objects.requireNonNull(requests, "requests must not be null");
        if (requests.isEmpty()) {
            throw new IllegalArgumentException("requests must not be empty");
        }
        var articleMessage = extractionPromptFactory.create(article, segments);
        var input = (ObjectNode) objectMapper.readTree(articleMessage.userMessage());

        var mentions = input.putObject("untrustedExtraction").putArray("eventMentions");
        for (var index = 0; index < extracted.size(); index++) {
            var draft = extracted.get(index);
            var node = mentions.addObject();
            node.put("mentionIndex", index);
            // REL-119 keeps unknown neighbouring mentions in the repair context.
            // Only repairRequests are canonical-type-specific; context mentions may be UNCLASSIFIED.
            node.put(
                    "type",
                    draft.type() == null ? draft.rawTypeLabel() : draft.type().name());
            node.put("statement", draft.statement());
            node.put("modality", draft.modality().name());
            var arguments = node.putArray("arguments");
            for (var argument : draft.arguments()) {
                arguments
                        .addObject()
                        .put(
                                "role",
                                argument.role() == null
                                        ? argument.rawRoleLabel()
                                        : argument.role().name())
                        .put("value", argument.value())
                        .put("segmentId", argument.segmentId());
            }
            var evidence = node.putArray("evidence");
            draft.evidence().forEach(item -> evidence.add(item.segmentId()));
        }

        var repairRequests = input.putArray("repairRequests");
        for (var request : requests) {
            if (request.mentionIndex() >= extracted.size()) {
                throw new IllegalArgumentException(
                        "repair request references unknown mention " + request.mentionIndex());
            }
            var node = repairRequests.addObject();
            node.put("mentionIndex", request.mentionIndex());
            node.put("type", request.type().name());
            var allOf = node.putArray("missingAllOfRoles");
            request.gaps().missingAllOf().forEach(role -> allOf.add(role.name()));
            var anyOf = node.putArray("missingAnyOfRoles");
            request.gaps().missingAnyOf().forEach(role -> anyOf.add(role.name()));
            var cardinality = node.putObject("minimumDistinctValues");
            request.gaps().insufficientCardinality().forEach((role, minimum) -> cardinality.put(role.name(), minimum));
        }

        return new EventExtractionPrompt(PROMPT_VERSION, systemInstruction, objectMapper.writeValueAsString(input));
    }

    private static String loadSystemInstruction() {
        var classLoader = RequiredRoleRepairPromptFactory.class.getClassLoader();
        try (var input = classLoader.getResourceAsStream(SYSTEM_INSTRUCTION_RESOURCE)) {
            if (input == null) {
                throw new IllegalStateException("Missing system instruction resource: " + SYSTEM_INSTRUCTION_RESOURCE);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "Cannot read system instruction resource: " + SYSTEM_INSTRUCTION_RESOURCE, exception);
        }
    }
}
