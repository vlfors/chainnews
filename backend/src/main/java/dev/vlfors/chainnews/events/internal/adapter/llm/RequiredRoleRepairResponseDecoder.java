package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleArgumentDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRolePatchDraft;
import org.springframework.stereotype.Component;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

import java.util.List;
import java.util.Objects;

/**
 * Strictly decodes a schema-valid required-role repair response into
 * untrusted application patches.
 */
@Component
public final class RequiredRoleRepairResponseDecoder {

    static final String SCHEMA_ID =
            "https://chainnews.dev/schemas/event-extraction/required-role-repair/v1/response.schema.json";

    private final EventExtractionJsonSchemaValidator schemaValidator;
    private final ObjectReader responseReader;

    public RequiredRoleRepairResponseDecoder(ObjectMapper objectMapper) {
        Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.schemaValidator = new EventExtractionJsonSchemaValidator(objectMapper, SCHEMA_ID);
        this.responseReader = objectMapper
                .readerFor(ResponsePayload.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION);
    }

    /**
     * Validates the complete response before decoding any patch.
     *
     * @param rawResponse untrusted text returned by an LLM
     * @return an immutable list of unvalidated patches
     */
    public List<RequiredRolePatchDraft> decode(String rawResponse) {
        schemaValidator.validate(rawResponse);
        try {
            ResponsePayload response = responseReader.readValue(rawResponse);
            return response.patches().stream().map(PatchPayload::toDraft).toList();
        } catch (RuntimeException exception) {
            throw new EventExtractionResponseDecodingException();
        }
    }

    private record ResponsePayload(List<PatchPayload> patches) {}

    private record PatchPayload(int mentionIndex, List<ArgumentPayload> arguments) {

        private RequiredRolePatchDraft toDraft() {
            return new RequiredRolePatchDraft(
                    mentionIndex,
                    arguments.stream().map(ArgumentPayload::toDraft).toList());
        }
    }

    private record ArgumentPayload(EventArgumentRole role, String value, EvidencePayload evidence) {

        private RequiredRoleArgumentDraft toDraft() {
            return new RequiredRoleArgumentDraft(role, value, evidence.segmentId(), evidence.quote());
        }
    }

    private record EvidencePayload(String segmentId, String quote) {}
}
