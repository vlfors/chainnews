package dev.vlfors.chainnews.ingestion.internal.adapter.outbox;

import dev.vlfors.chainnews.ingestion.internal.application.RequeueDeadOutboxEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/outbox-events")
@Profile("!prod & !production")
@ConditionalOnProperty(prefix = "chainnews.ingestion.outbox", name = "requeue-enabled", havingValue = "true")
class OutboxOperationsController {

    private final RequeueDeadOutboxEvent requeue;

    OutboxOperationsController(RequeueDeadOutboxEvent requeue) {
        this.requeue = requeue;
    }

    @PostMapping("/{eventId}/requeue")
    ResponseEntity<Map<String, Object>> requeue(@PathVariable UUID eventId) {
        return switch (requeue.execute(eventId)) {
            case REQUEUED -> response(HttpStatus.ACCEPTED, eventId, "REQUEUED");
            case NOT_FOUND -> response(HttpStatus.NOT_FOUND, eventId, "NOT_FOUND");
            case NOT_DEAD -> response(HttpStatus.CONFLICT, eventId, "EVENT_NOT_DEAD");
        };
    }

    private ResponseEntity<Map<String, Object>> response(HttpStatus status, UUID eventId, String result) {
        return ResponseEntity.status(status)
                .body(Map.of(
                        "eventId", eventId,
                        "result", result));
    }
}
