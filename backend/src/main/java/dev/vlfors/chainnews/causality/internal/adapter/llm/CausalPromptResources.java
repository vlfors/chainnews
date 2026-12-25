package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * Versioned, immutable prompt and schema resources with their content digests. A new
 * semantics requires a new version directory.
 */
public record CausalPromptResources(
        String promptVersion,
        String schemaVersion,
        String system,
        String userTemplate,
        String repairTemplate,
        String schema,
        String promptDigest,
        String schemaDigest) {
    public static final String PROMPT_VERSION = "causal-prompt-v7-fact-inference-paths";
    public static final String SCHEMA_VERSION = "causal-schema-v2";
    public static final String SCHEMA_ID =
            "https://chainnews.dev/schemas/causality/v2/analysis-batch-result.schema.json";

    /** Content digests of the released prompt v7 and schema v2 resources. */
    static final String RELEASED_PROMPT_DIGEST = "e39512bd6d69425da6aa3b9c4afe37d382823c781962ffb1ddd4c6c6c3c33ba9";

    static final String RELEASED_SCHEMA_DIGEST = "90e7e16da9d88d788eae4182f123dd783d9c8972103d60ea7047a23de4ff4be1";

    public static CausalPromptResources load() {
        var system = read("prompts/causality/v4/system-v5.md");
        var user = read("prompts/causality/v4/user-template.md");
        var repair = read("prompts/causality/v4/repair-template.md");
        var schema = read("schemas/causality/v2/analysis-batch-result.schema.json");
        var promptDigest = CausalFingerprint.sha256(system + "\u0000" + user + "\u0000" + repair);
        var schemaDigest = CausalFingerprint.sha256(schema);
        verifyReleased(promptDigest, schemaDigest);
        return new CausalPromptResources(
                PROMPT_VERSION, SCHEMA_VERSION, system, user, repair, schema, promptDigest, schemaDigest);
    }

    /** Startup check that the loaded content is exactly the released content of its logical version. */
    static void verifyReleased(String promptDigest, String schemaDigest) {
        if (!RELEASED_PROMPT_DIGEST.equals(promptDigest)) {
            throw new IllegalStateException(PROMPT_VERSION + " content differs from the released digest");
        }
        if (!RELEASED_SCHEMA_DIGEST.equals(schemaDigest)) {
            throw new IllegalStateException(SCHEMA_VERSION + " content differs from the released digest");
        }
    }

    /** Byte-stable prefix: instructions and schema only, no timestamps, batch ids or other dynamics. */
    public String stablePrefix() {
        return system.strip() + "\n\n## Output JSON schema\n\n" + schema.strip() + "\n";
    }

    private static String read(String path) {
        try (var stream = new ClassPathResource(path).getInputStream()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException missing) {
            throw new UncheckedIOException("missing causality resource " + path, missing);
        }
    }
}
