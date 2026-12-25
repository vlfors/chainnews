package dev.vlfors.chainnews.events.internal.adapter.messaging;

import com.openai.errors.OpenAIInvalidDataException;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractPersistedArticleEvents;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractionCallException;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractionResponseException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.support.KafkaHeaders;
import tools.jackson.databind.ObjectMapper;

import javax.net.ssl.SSLHandshakeException;
import java.io.InterruptedIOException;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class NewsReceivedDeadLetterRecovererTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void deadLettersThenMarksArticleFailed() {
        var deadLetters = mock(ConsumerRecordRecoverer.class);
        var extraction = mock(ExtractPersistedArticleEvents.class);
        var articleId = UUID.randomUUID();
        var record = record(objectMapper.writeValueAsString(new NewsReceivedMessage(
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                Instant.parse("2026-10-26T12:00:00Z"),
                NewsReceivedMessage.CURRENT_SCHEMA_VERSION,
                UUID.randomUUID(),
                articleId)));
        var failure = new IllegalArgumentException("argument must occur verbatim");

        new NewsReceivedDeadLetterRecoverer(deadLetters, objectMapper, extraction).accept(record, failure);

        var order = inOrder(deadLetters, extraction);
        order.verify(deadLetters).accept(record, failure);
        order.verify(extraction).markFailed(articleId, "PROVIDER_FAILED", 1);
    }

    @Test
    void storesTheRootTransportCodeAndDeliveryAttemptWithoutTheProviderBody() {
        var deadLetters = mock(ConsumerRecordRecoverer.class);
        var extraction = mock(ExtractPersistedArticleEvents.class);
        var articleId = UUID.randomUUID();
        var record = record(objectMapper.writeValueAsString(new NewsReceivedMessage(
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                Instant.parse("2026-10-26T12:00:00Z"),
                NewsReceivedMessage.CURRENT_SCHEMA_VERSION,
                UUID.randomUUID(),
                articleId)));
        record.headers()
                .add(
                        KafkaHeaders.DELIVERY_ATTEMPT,
                        ByteBuffer.allocate(4).putInt(10).array());
        var secret = "sk-or-secret prompt body";
        var failure = new ListenerExecutionFailedException(
                "listener failed",
                new EventExtractionCallException(new SocketException("Network is unreachable: " + secret)));

        new NewsReceivedDeadLetterRecoverer(deadLetters, objectMapper, extraction).accept(record, failure);

        verify(extraction).markFailed(articleId, "NETWORK_UNREACHABLE", 10);
    }

    @Test
    void classifiesTimeoutTlsHttpInvalidResponseAndPersistence() {
        assertCode(new InterruptedIOException("timeout"), "PROVIDER_TIMEOUT");
        assertCode(new SSLHandshakeException("terminated"), "TLS_FAILURE");
        assertCode(
                new EventExtractionCallException(new IllegalStateException("HTTP 401 " + "secret-body")), "HTTP_4XX");
        assertCode(new SecretResponseException("prompt must not be stored"), "INVALID_RESPONSE");
        assertCode(
                new EventExtractionCallException(
                        new OpenAIInvalidDataException("provider envelope did not match the SDK")),
                "INVALID_RESPONSE");
        assertCode(new SQLException("duplicate key secret"), "PERSISTENCE_FAILED");
    }

    @Test
    void unreadablePayloadIsOnlyDeadLettered() {
        var deadLetters = mock(ConsumerRecordRecoverer.class);
        var extraction = mock(ExtractPersistedArticleEvents.class);
        var record = record("not json");
        var failure = new IllegalArgumentException("bad payload");

        new NewsReceivedDeadLetterRecoverer(deadLetters, objectMapper, extraction).accept(record, failure);

        verify(deadLetters).accept(record, failure);
        verifyNoInteractions(extraction);
    }

    private void assertCode(Exception failure, String code) {
        var deadLetters = mock(ConsumerRecordRecoverer.class);
        var extraction = mock(ExtractPersistedArticleEvents.class);
        var articleId = UUID.randomUUID();
        var record = record(objectMapper.writeValueAsString(new NewsReceivedMessage(
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                Instant.parse("2026-10-26T12:00:00Z"),
                NewsReceivedMessage.CURRENT_SCHEMA_VERSION,
                UUID.randomUUID(),
                articleId)));

        new NewsReceivedDeadLetterRecoverer(deadLetters, objectMapper, extraction)
                .accept(record, new ListenerExecutionFailedException("listener failed", failure));

        verify(extraction).markFailed(articleId, code, 1);
    }

    private static ConsumerRecord<String, String> record(String value) {
        return new ConsumerRecord<>("news.received", 0, 7L, "key", value);
    }

    private static final class SecretResponseException extends EventExtractionResponseException {
        private SecretResponseException(String message) {
            super(message);
        }
    }
}
