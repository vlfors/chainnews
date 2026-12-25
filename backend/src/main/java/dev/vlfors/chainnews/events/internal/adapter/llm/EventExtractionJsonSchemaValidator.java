package dev.vlfors.chainnews.events.internal.adapter.llm;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Objects;

/**
 * Validates untrusted LLM output before it is decoded into extraction drafts.
 *
 * <p>The schema is loaded and initialized once when this component is created.
 * A response either passes as a whole or is rejected; no partial result is
 * returned.</p>
 */
@Component
public final class EventExtractionJsonSchemaValidator {

    /** REL-119 open event-only envelope with per-element application validation. */
    private static final String SCHEMA_ID = "https://chainnews.dev/schemas/event-extraction/v8/response.schema.json";
    /** @deprecated Replay identifier for the old combined proposition response. */
    @Deprecated
    static final String PROPOSITION_SCHEMA_ID =
            "https://chainnews.dev/schemas/event-extraction/v7/response.schema.json";

    private final ObjectMapper objectMapper;
    private final Schema schema;

    /** Validates the current lexical-claim schema. */
    public EventExtractionJsonSchemaValidator(ObjectMapper objectMapper) {
        this(objectMapper, SCHEMA_ID);
    }

    @Autowired
    public EventExtractionJsonSchemaValidator(
            ObjectMapper objectMapper,
            @Value("${chainnews.events.extraction.propositions-v2-enabled:false}") boolean propositionsV2) {
        this(objectMapper, SCHEMA_ID);
    }

    EventExtractionJsonSchemaValidator(ObjectMapper objectMapper, String schemaId) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.schema = loadSchema(Objects.requireNonNull(schemaId, "schemaId must not be null"));
    }

    /**
     * Rejects malformed JSON and every response that violates the versioned
     * event extraction schema.
     *
     * @param rawResponse untrusted text returned by an LLM
     * @throws InvalidEventExtractionResponseException when validation fails
     */
    public void validate(String rawResponse) {
        var response = parse(rawResponse);
        var violations = schema
                .validate(response, context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)))
                .stream()
                .map(error -> error.getInstanceLocation() + " [" + error.getKeyword() + "]: " + error.getMessage())
                .sorted()
                .toList();

        if (!violations.isEmpty()) {
            throw new InvalidEventExtractionResponseException(violations);
        }
    }

    private JsonNode parse(String rawResponse) {
        if (rawResponse == null || rawResponse.isBlank()) {
            throw malformedJson();
        }
        try {
            var response = objectMapper.readTree(rawResponse);
            if (response == null) {
                throw malformedJson();
            }
            return response;
        } catch (JacksonException exception) {
            throw malformedJson();
        }
    }

    private static InvalidEventExtractionResponseException malformedJson() {
        return new InvalidEventExtractionResponseException(List.of("$ [syntax]: malformed JSON"));
    }

    private static Schema loadSchema(String schemaId) {
        var registry = SchemaRegistry.withDefaultDialect(
                SpecificationVersion.DRAFT_2020_12,
                builder -> builder.schemaIdResolvers(
                        resolvers -> resolvers.mapPrefix("https://chainnews.dev/schemas", "classpath:schemas")));
        var schema = registry.getSchema(SchemaLocation.of(schemaId));
        schema.initializeValidators();
        return schema;
    }
}
