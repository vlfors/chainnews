package dev.vlfors.chainnews.candidates.internal.adapter.configuration;

import dev.vlfors.chainnews.candidates.internal.adapter.messaging.CandidateEventFactsMapper;
import dev.vlfors.chainnews.candidates.internal.adapter.persistence.CandidateFactsContractException;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateEventFactsStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFacts;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFactsBootstrapReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Component
@Order(20)
@ConditionalOnProperty(prefix = "chainnews.candidates", name = "enabled", havingValue = "true", matchIfMissing = true)
class CandidateFactsBootstrap implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(CandidateFactsBootstrap.class);
    private final CanonicalEventFactsBootstrapReader reader;
    private final CandidateEventFactsStore store;
    private final CandidateSearchProperties properties;
    private final CandidateSearchTelemetry telemetry;

    CandidateFactsBootstrap(
            CanonicalEventFactsBootstrapReader reader,
            CandidateEventFactsStore store,
            CandidateSearchProperties properties,
            CandidateSearchTelemetry telemetry) {
        this.reader = reader;
        this.store = store;
        this.properties = properties;
        this.telemetry = telemetry;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.enabled()) return;
        String cursor = null;
        do {
            var page = reader.readAfter(cursor, 250);
            for (var wire : page.items()) apply(wire);
            cursor = page.nextCursor();
        } while (cursor != null);
    }

    /**
     * A permanent contract error of one historical Event is the bootstrap analogue of a DLT
     * record: it is counted and skipped, so the remaining facts are still projected.
     */
    void apply(CanonicalEventFacts wire) {
        try {
            store.apply(messageId(wire), CandidateEventFactsMapper.map(wire));
        } catch (CandidateFactsContractException | IllegalArgumentException contractError) {
            telemetry.deadLetter();
            log.warn(
                    "candidate bootstrap rejected facts eventId={} factsVersion={} error={}",
                    wire.eventId(),
                    wire.eventFactsVersion(),
                    contractError.getClass().getSimpleName());
        }
    }

    static UUID messageId(CanonicalEventFacts wire) {
        return UUID.nameUUIDFromBytes(("candidate-bootstrap-v1|" + wire.eventId()
                        + "|" + wire.eventFactsVersion()
                        + "|" + wire.membershipVersion()
                        + "|" + wire.snapshotVersion())
                .getBytes(StandardCharsets.UTF_8));
    }
}
