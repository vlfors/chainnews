package dev.vlfors.chainnews.causality.internal.application.analysis;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class CausalRetryBackoffTest {
    @ParameterizedTest
    @CsvSource({"1, 1, 1", "2, 2, 2", "7, 64, 64", "8, 64, 128", "11, 64, 1024", "12, 64, 1024"})
    void preservesJobAndModelReviewExponentCaps(int attempt, long jobSeconds, long reviewSeconds) {
        var baseDelay = Duration.ofSeconds(1);

        assertThat(CausalRetryBackoff.forJob(baseDelay, attempt)).isEqualTo(Duration.ofSeconds(jobSeconds));
        assertThat(CausalRetryBackoff.forModelReview(baseDelay, Duration.ofHours(1), attempt))
                .isEqualTo(Duration.ofSeconds(reviewSeconds));
    }

    @Test
    void modelReviewStillHonorsTheConfiguredMaximumDelay() {
        var maxDelay = Duration.ofMinutes(2);

        assertThat(CausalRetryBackoff.forModelReview(Duration.ofSeconds(30), maxDelay, 5))
                .isEqualTo(maxDelay);
    }
}
