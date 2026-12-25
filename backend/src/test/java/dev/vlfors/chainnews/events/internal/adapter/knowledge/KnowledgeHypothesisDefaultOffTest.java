package dev.vlfors.chainnews.events.internal.adapter.knowledge;

import dev.vlfors.chainnews.events.knowledgehypotheses.KnowledgeHypothesis;
import dev.vlfors.chainnews.events.knowledgehypotheses.VerifiedKnowledgeReader;
import dev.vlfors.chainnews.events.internal.application.knowledge.ManageKnowledgeHypotheses;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class KnowledgeHypothesisDefaultOffTest {
    private final ApplicationContextRunner context =
            new ApplicationContextRunner().withUserConfiguration(TestConfiguration.class);

    @Test
    void missingOptInHasNoWriterAndReturnsTheEmptyReader() {
        context.run(result -> {
            assertThat(result).doesNotHaveBean(JdbcKnowledgeHypothesisLedger.class);
            assertThat(result).doesNotHaveBean(ManageKnowledgeHypotheses.class);
            var reader = result.getBean(VerifiedKnowledgeReader.class);
            assertThat(reader.findVerified(KnowledgeHypothesis.SubjectKind.ENTITY, UUID.randomUUID()))
                    .isEmpty();
        });
    }

    @Import({
        KnowledgeHypothesisConfiguration.class,
        JdbcKnowledgeHypothesisLedger.class,
        JdbcVerifiedKnowledgeReader.class,
        ManageKnowledgeHypotheses.class
    })
    static class TestConfiguration {}
}
