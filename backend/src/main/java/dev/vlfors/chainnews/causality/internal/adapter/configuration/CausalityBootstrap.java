package dev.vlfors.chainnews.causality.internal.adapter.configuration;

import dev.vlfors.chainnews.causality.internal.application.analysis.RegisterCandidateInput;
import dev.vlfors.chainnews.causality.internal.application.port.ActiveCandidateTargetSetBootstrapReader;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Kafka retention is not a bootstrap mechanism: active target sets are paged in once. */
@Component
@Order(20)
@ConditionalOnProperty(prefix = "chainnews.causality", name = "enabled", havingValue = "true", matchIfMissing = true)
class CausalityBootstrap implements ApplicationRunner {
    private final RegisterCandidateInput register;
    private final ActiveCandidateTargetSetBootstrapReader reader;

    CausalityBootstrap(RegisterCandidateInput register, ActiveCandidateTargetSetBootstrapReader reader) {
        this.register = register;
        this.reader = reader;
    }

    @Override
    public void run(ApplicationArguments args) {
        register.bootstrap(reader);
    }
}
