package dev.vlfors.chainnews.causality.internal.application.analysis;

import com.openai.errors.OpenAIInvalidDataException;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLHandshakeException;
import java.io.InterruptedIOException;
import java.net.SocketException;

import static org.assertj.core.api.Assertions.assertThat;

class ProviderFailureCodeTest {
    @Test
    void classifiesTheBoundedTransportFailuresSeenInTheLiveRun() {
        assertThat(ProviderFailureCode.classify(failure(new SocketException("Network is unreachable"))))
                .isEqualTo("PROVIDER_NETWORK_UNREACHABLE");
        assertThat(ProviderFailureCode.classify(failure(new InterruptedIOException("timeout"))))
                .isEqualTo("PROVIDER_TIMEOUT");
        assertThat(ProviderFailureCode.classify(failure(new SSLHandshakeException("terminated"))))
                .isEqualTo("PROVIDER_TLS_FAILURE");
        assertThat(ProviderFailureCode.classify(new ProviderCallException("HTTP 429 rate limit", null)))
                .isEqualTo("PROVIDER_RATE_LIMIT");
        assertThat(ProviderFailureCode.classify(
                        failure(new OpenAIInvalidDataException("provider envelope did not match the SDK"))))
                .isEqualTo("PROVIDER_INVALID_RESPONSE");
    }

    @Test
    void neverCopiesAnUnboundedProviderMessageIntoThePersistedCode() {
        assertThat(ProviderFailureCode.classify(new ProviderCallException("secret response body", null)))
                .isEqualTo("PROVIDER_FAILED");
    }

    private static ProviderCallException failure(Exception cause) {
        return new ProviderCallException("provider call failed", cause);
    }
}
