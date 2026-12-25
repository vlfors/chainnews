package dev.vlfors.chainnews.llmbudget.internal.application;

import com.openai.errors.OpenAIInvalidDataException;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallOutcomeUnknownException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultPaidCallGateTest {

    private static final PaidCallRequest REQUEST = new PaidCallRequest(
            PaidCallStage.EXTRACTION,
            "2b98df99-60ab-406c-b909-90940c994edf:PRIMARY",
            1,
            1,
            "PRIMARY",
            "openrouter",
            "openai/gpt-5.6-luna",
            100);

    @Test
    void settledAttemptConflictIsTechnicalFailureNotBudgetPause() {
        var repository = mock(BudgetRepository.class);
        when(repository.reserve(any(), any(), any())).thenReturn(BudgetRepository.Reservation.block("ATTEMPT_SETTLED"));

        assertThatExceptionOfType(IllegalStateException.class)
                .isThrownBy(() -> gate(repository).call(REQUEST, () -> "unused", ignored -> null))
                .withMessageContaining("ATTEMPT_SETTLED");
    }

    @Test
    void actualBudgetRefusalRemainsResumableBudgetPause() {
        var repository = mock(BudgetRepository.class);
        when(repository.reserve(any(), any(), any())).thenReturn(BudgetRepository.Reservation.block("USD_LIMIT"));

        assertThatExceptionOfType(PaidBudgetBlockedException.class)
                .isThrownBy(() -> gate(repository).call(REQUEST, () -> "unused", ignored -> null))
                .withMessageContaining("USD_LIMIT");
    }

    @Test
    void suppliesTheReservedOutputLimitToTheProvider() {
        var repository = mock(BudgetRepository.class);
        var attemptId = UUID.randomUUID();
        when(repository.reserve(any(), any(), any())).thenReturn(BudgetRepository.Reservation.allow(attemptId, 17));
        when(repository.dispatch(any(), any())).thenReturn(BudgetRepository.Decision.allow());

        var requestedLimit = gate(repository).callWithOutputLimit(REQUEST, maximum -> maximum, ignored -> null);

        assertThat(requestedLimit).isEqualTo(17);
    }

    @Test
    void disabledGateSuppliesNoOutputLimit() {
        var requestedLimit = PaidCallGate.disabled().callWithOutputLimit(REQUEST, maximum -> maximum, ignored -> null);

        assertThat(requestedLimit).isNull();
    }

    @Test
    void article22DecodeFailurePreservesTheProviderErrorAndDeduplicatesDelivery() {
        var repository = mock(BudgetRepository.class);
        var attemptId = UUID.randomUUID();
        var failure = new OpenAIInvalidDataException("scripted unreadable response");
        when(repository.reserve(any(), any(), any()))
                .thenReturn(
                        BudgetRepository.Reservation.allow(attemptId, 1000),
                        BudgetRepository.Reservation.block("ATTEMPT_OUTCOME_UNKNOWN"));
        when(repository.dispatch(any(), any())).thenReturn(BudgetRepository.Decision.allow());
        var gate = gate(repository);
        var providerCalls = new AtomicInteger();
        Supplier<String> provider = () -> {
            providerCalls.incrementAndGet();
            throw failure;
        };

        assertThatExceptionOfType(PaidCallOutcomeUnknownException.class)
                .isThrownBy(() -> gate.call(REQUEST, provider, ignored -> null))
                .withMessageContaining("OPENAIINVALIDDATAEXCEPTION")
                .withCause(failure);
        assertThatExceptionOfType(PaidCallOutcomeUnknownException.class)
                .isThrownBy(() -> gate.call(REQUEST, provider, ignored -> null))
                .withMessageContaining("ATTEMPT_OUTCOME_UNKNOWN");
        assertThat(providerCalls).hasValue(1);
        verify(repository)
                .outcomeUnknown(attemptId, "OPENAIINVALIDDATAEXCEPTION", Instant.parse("2026-12-02T00:00:00Z"));
    }

    private static DefaultPaidCallGate gate(BudgetRepository repository) {
        return new DefaultPaidCallGate(
                repository, Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC), ZoneOffset.UTC);
    }
}
