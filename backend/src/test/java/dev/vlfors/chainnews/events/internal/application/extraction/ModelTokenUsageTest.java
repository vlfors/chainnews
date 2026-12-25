package dev.vlfors.chainnews.events.internal.application.extraction;

import dev.vlfors.chainnews.events.internal.application.port.ModelTokenUsage;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class ModelTokenUsageTest {

    @Test
    void addsKnownPartsAndKeepsAPartUnknownOnlyWhenNoAddendKnowsIt() {
        var first = new ModelTokenUsage(100, 20, null);
        var second = new ModelTokenUsage(50, null, null);

        assertThat(ModelTokenUsage.plus(first, second)).isEqualTo(new ModelTokenUsage(150, 20, null));
        assertThat(ModelTokenUsage.plus(null, second)).isEqualTo(second);
        assertThat(ModelTokenUsage.plus(first, null)).isEqualTo(first);
        assertThat(ModelTokenUsage.plus(null, null)).isNull();
    }

    @Test
    void rejectsNegativeCounts() {
        assertThatIllegalArgumentException().isThrownBy(() -> new ModelTokenUsage(-1, 0, 0));
    }
}
