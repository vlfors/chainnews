package dev.vlfors.chainnews.validation.internal.adapter;

import dev.vlfors.chainnews.validation.internal.adapter.persistence.JdbcMediatedCausalPathStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class MediatedCausalPathDefaultOffTest {
    private final ApplicationContextRunner context =
            new ApplicationContextRunner().withUserConfiguration(JdbcMediatedCausalPathStore.class);

    @Test
    void missingOptInDoesNotCreateThePathStore() {
        context.run(result -> assertThat(result).doesNotHaveBean(JdbcMediatedCausalPathStore.class));
    }
}
