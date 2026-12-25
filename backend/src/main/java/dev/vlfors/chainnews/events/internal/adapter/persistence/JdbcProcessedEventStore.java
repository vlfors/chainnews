package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.ConsumedEvent;
import dev.vlfors.chainnews.events.internal.application.port.ProcessedEventStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.ZoneOffset;

@Repository
class JdbcProcessedEventStore implements ProcessedEventStore {

    private final JdbcClient jdbcClient;

    JdbcProcessedEventStore(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public boolean claim(ConsumedEvent event, Instant processedAt) {
        return jdbcClient
                        .sql("""
                        INSERT INTO consumer_inbox (
                            consumer_name,
                            event_id,
                            event_type,
                            processed_at
                        )
                        VALUES (
                            :consumerName,
                            :eventId,
                            :eventType,
                            :processedAt
                        )
                        ON CONFLICT (consumer_name, event_id) DO NOTHING
                        """)
                        .param("consumerName", event.consumerName())
                        .param("eventId", event.eventId())
                        .param("eventType", event.eventType())
                        .param("processedAt", processedAt.atOffset(ZoneOffset.UTC))
                        .update()
                == 1;
    }
}
