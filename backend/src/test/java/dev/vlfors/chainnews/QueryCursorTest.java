package dev.vlfors.chainnews.query;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryCursorTest {
    private static final String OLD_KEY = "old-test-key-at-least-32-bytes-long";
    private static final String NEW_KEY = "new-test-key-at-least-32-bytes-long";
    private static final Instant NOW = Instant.parse("2026-12-10T08:00:00Z");
    private static final QueryCursor.Position POSITION = new QueryCursor.Position(NOW, UUID.randomUUID());

    @Test
    void acceptsPreviousKeyDuringRotationAndIssuesNewTokenWithoutRenewingExpiry() {
        var old = cursor(OLD_KEY, "", NOW);
        var active = cursor(NEW_KEY, OLD_KEY, NOW.plusSeconds(60));
        var state = old.open(null, "events");

        var continuation = active.open(old.next(state, "events", POSITION), "events");

        assertThat(continuation).isEqualTo(new QueryCursor.State(POSITION, state.expiresAt()));
        assertThat(cursor(NEW_KEY, "", NOW).open(active.next(continuation, "events", POSITION), "events"))
                .isEqualTo(continuation);
    }

    @Test
    void rejectsExpiredCursorForTheSameQuery() {
        var cursor = cursor(NEW_KEY, "", NOW);
        String token = cursor.next(cursor.open(null, "events"), "events", POSITION);

        assertThatThrownBy(() -> cursor(NEW_KEY, "", NOW.plusSeconds(900)).open(token, "events"))
                .isInstanceOf(QueryFailure.class)
                .hasMessage("INVALID_CURSOR");
    }

    @Test
    void rejectsTamperedSignatureAndWrongRoute() {
        var cursor = cursor(NEW_KEY, "", NOW);
        String token = cursor.next(cursor.open(null, "chains"), "chains", POSITION);
        int signatureStart = token.indexOf('.') + 1;
        char replacement = token.charAt(signatureStart) == 'A' ? 'B' : 'A';
        String tampered = token.substring(0, signatureStart) + replacement + token.substring(signatureStart + 1);

        assertThatThrownBy(() -> cursor.open(tampered, "chains")).isInstanceOf(QueryFailure.class);
        assertThatThrownBy(() -> cursor.open(token, "event-chains")).isInstanceOf(QueryFailure.class);
    }

    private static QueryCursor cursor(String active, String previous, Instant now) {
        return new QueryCursor(active, previous, Clock.fixed(now, ZoneOffset.UTC));
    }
}
