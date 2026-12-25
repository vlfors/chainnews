package dev.vlfors.chainnews.validation.internal.adapter.configuration;

import dev.vlfors.chainnews.validation.internal.application.hypothesis.RegisterRelationHypotheses;
import dev.vlfors.chainnews.validation.internal.application.port.ActiveCandidateTargetSetBootstrapReader;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Already active candidate pairs get their hypotheses and bindings once, through the online path. */
@Component
@Order(15)
@ConditionalOnProperty(prefix = "chainnews.validation", name = "enabled", havingValue = "true", matchIfMissing = true)
class ValidationBootstrap implements ApplicationRunner {
    private final RegisterRelationHypotheses register;
    private final ActiveCandidateTargetSetBootstrapReader reader;

    ValidationBootstrap(RegisterRelationHypotheses register, ActiveCandidateTargetSetBootstrapReader reader) {
        this.register = register;
        this.reader = reader;
    }

    @Override
    public void run(ApplicationArguments args) {
        register.bootstrap(reader);
    }
}
