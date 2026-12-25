package dev.vlfors.chainnews.causality.internal.adapter.llm;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CausalPromptResourcesTest {
    @Test
    void loadedResourcesMatchTheReleasedDigestsOfTheirVersion() {
        var resources = CausalPromptResources.load();

        assertThat(resources.promptDigest()).isEqualTo(CausalPromptResources.RELEASED_PROMPT_DIGEST);
        assertThat(resources.schemaDigest()).isEqualTo(CausalPromptResources.RELEASED_SCHEMA_DIGEST);
    }

    @Test
    void changedContentUnderTheSameVersionStopsTheStartup() {
        var other = "0".repeat(64);

        assertThatThrownBy(
                        () -> CausalPromptResources.verifyReleased(other, CausalPromptResources.RELEASED_SCHEMA_DIGEST))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(CausalPromptResources.PROMPT_VERSION);
        assertThatThrownBy(
                        () -> CausalPromptResources.verifyReleased(CausalPromptResources.RELEASED_PROMPT_DIGEST, other))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("causal-schema-v2");
    }
}
