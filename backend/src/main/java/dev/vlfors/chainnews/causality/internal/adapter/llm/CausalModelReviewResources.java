package dev.vlfors.chainnews.causality.internal.adapter.llm;

import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** Versioned prompt/schema used solely for Terra/Sol adjudication. */
record CausalModelReviewResources(String system, String schema, String promptVersion, String schemaVersion) {
    /** @deprecated Lexical adjudication prompt. The application loads {@link #FINAL_PROMPT_VERSION}. */
    @Deprecated
    static final String PROMPT_VERSION = "causal-adjudication-prompt-v6";
    /** @deprecated Lexical adjudication schema. The application loads {@link #FINAL_SCHEMA_VERSION}. */
    @Deprecated
    static final String SCHEMA_VERSION = "causal-adjudication-schema-v3";

    static final String FINAL_PROMPT_VERSION = "causal-adjudication-prompt-v10-field-contract";
    static final String FINAL_SCHEMA_VERSION = "causal-adjudication-schema-v4";

    /** @deprecated Prompt v6 and schema v3. {@link #loadFinal()} is the adjudication contract. */
    @Deprecated
    static CausalModelReviewResources load() {
        return new CausalModelReviewResources(
                read("prompts/causality/adjudication-v6/system.md"),
                read("schemas/causality/adjudication-v3/review-result.schema.json"),
                PROMPT_VERSION,
                SCHEMA_VERSION);
    }

    /** REL-69. Self-contained Terra/Sol verdict. */
    static CausalModelReviewResources loadFinal() {
        return new CausalModelReviewResources(
                read("prompts/causality/adjudication-v7/system.md"),
                read("schemas/causality/adjudication-v4/review-result.schema.json"),
                FINAL_PROMPT_VERSION,
                FINAL_SCHEMA_VERSION);
    }

    private static String read(String path) {
        try (var stream = new ClassPathResource(path).getInputStream()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException missing) {
            throw new UncheckedIOException("missing causal adjudication resource " + path, missing);
        }
    }
}
