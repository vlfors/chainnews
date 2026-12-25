package dev.vlfors.chainnews.events.internal.adapter.llm;

import tools.jackson.databind.ObjectMapper;

import java.util.HashMap;
import java.util.Map;

/**
 * Test extractor. It receives only the source text and returns a frozen model response for that
 * text. It does not read the gold labels.
 */
final class DeterministicSemanticExtractor {
    private final Map<String, String> responses = new HashMap<>();

    DeterministicSemanticExtractor() {
        try {
            var root = new ObjectMapper()
                    .readTree(getClass()
                            .getResourceAsStream("/fixtures/event-extraction/proposition-responses-v1.json")
                            .readAllBytes());
            for (var item : root.path("cases")) {
                responses.put(
                        item.path("segment").asString(), item.path("response").toString());
            }
        } catch (Exception failed) {
            throw new IllegalStateException("frozen proposition responses are unreadable", failed);
        }
    }

    String extract(String segment) {
        return responses.getOrDefault(segment, "{\"eventMentions\":[],\"relationClaims\":[]}");
    }
}
