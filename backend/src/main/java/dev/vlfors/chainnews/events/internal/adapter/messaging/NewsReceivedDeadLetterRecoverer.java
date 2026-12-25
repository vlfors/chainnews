package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.extraction.ExtractPersistedArticleEvents;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractionFailureCode;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.support.KafkaHeaders;
import tools.jackson.databind.ObjectMapper;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Dead-letters a {@code news.received} record and then marks its article
 * {@code FAILED}, so a given-up article is not left looking unprocessed.
 *
 * <p>The DLT publication comes first: if the state update fails, the record
 * is still preserved. An unreadable payload has no article to mark. The
 * stored cause is a bounded code from the exception chain, never the provider
 * body, prompt or exception text.</p>
 */
final class NewsReceivedDeadLetterRecoverer implements ConsumerRecordRecoverer {

    private static final Logger log = LoggerFactory.getLogger(NewsReceivedDeadLetterRecoverer.class);

    private final ConsumerRecordRecoverer deadLetters;
    private final ObjectMapper objectMapper;
    private final ExtractPersistedArticleEvents extraction;

    NewsReceivedDeadLetterRecoverer(
            ConsumerRecordRecoverer deadLetters, ObjectMapper objectMapper, ExtractPersistedArticleEvents extraction) {
        this.deadLetters = Objects.requireNonNull(deadLetters);
        this.objectMapper = Objects.requireNonNull(objectMapper);
        this.extraction = Objects.requireNonNull(extraction);
    }

    @Override
    public void accept(ConsumerRecord<?, ?> record, Exception exception) {
        deadLetters.accept(record, exception);
        NewsReceivedMessage message;
        try {
            message = objectMapper.readValue(String.valueOf(record.value()), NewsReceivedMessage.class);
        } catch (RuntimeException unreadable) {
            return;
        }
        var code = ExtractionFailureCode.classify(exception);
        var attempts = attempts(record);
        extraction.markFailed(message.articleId(), code, attempts);
        log.warn(
                "Article extraction dead-lettered articleId={} eventId={} stage=extraction code={} attempts={}",
                message.articleId(),
                message.eventId(),
                code,
                attempts);
    }

    private static int attempts(ConsumerRecord<?, ?> record) {
        Header header = record.headers().lastHeader(KafkaHeaders.DELIVERY_ATTEMPT);
        if (header == null || header.value() == null || header.value().length != 4) return 1;
        var value = ByteBuffer.wrap(header.value()).getInt();
        return value < 1 ? 1 : value;
    }
}
