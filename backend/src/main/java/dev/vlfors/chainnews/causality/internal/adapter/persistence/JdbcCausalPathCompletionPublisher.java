package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathCompleted;
import dev.vlfors.chainnews.causality.internal.application.port.CausalPathCompletionPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.time.ZoneOffset;

@Repository
class JdbcCausalPathCompletionPublisher implements CausalPathCompletionPublisher {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    JdbcCausalPathCompletionPublisher(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void publish(CausalPathCompleted completed) {
        jdbc.sql("""
                INSERT INTO outbox_events(event_id,aggregate_type,aggregate_id,aggregate_version,event_type,topic,
                    partition_key,correlation_id,causation_id,schema_version,payload,status,attempt_count,
                    available_at,created_at)
                VALUES (:event,'CausalPathJob',:aggregate,:version,'causal-path.completed',:topic,:partition,
                    :correlation,:causation,1,CAST(:payload AS JSONB),'PENDING',0,:at,:at)
                ON CONFLICT (aggregate_type,aggregate_id,aggregate_version,event_type) DO NOTHING
                """)
                .param("event", completed.messageId())
                .param("aggregate", completed.jobId())
                .param("version", completed.pathVersion())
                .param("topic", CausalPathCompleted.TOPIC)
                .param("partition", completed.sourceEventId().toString())
                .param("correlation", completed.correlationId())
                .param("causation", completed.causationId())
                .param("payload", json.writeValueAsString(completed))
                .param("at", completed.completedAt().atOffset(ZoneOffset.UTC))
                .update();
    }
}
