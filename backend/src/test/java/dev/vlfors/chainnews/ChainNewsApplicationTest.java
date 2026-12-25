package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
        properties = {
            "spring.flyway.enabled=false",
            "chainnews.ingestion.outbox.enabled=false",
            "chainnews.candidates.enabled=false",
            "chainnews.causality.enabled=false",
            "chainnews.validation.enabled=false",
            "chainnews.events.history-backfill.enabled=false",
            "chainnews.events.canonical-entities.enabled=false"
        })
class ChainNewsApplicationTest {

    @Test
    void contextLoads() {}
}
