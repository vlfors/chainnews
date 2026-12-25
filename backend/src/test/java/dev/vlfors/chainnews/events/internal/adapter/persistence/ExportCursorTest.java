package dev.vlfors.chainnews.events.internal.adapter.persistence;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExportCursorTest {
    private static final UUID LAST = UUID.fromString("00000000-0000-0000-0000-000000000042");

    @Test
    void roundTripsWithinItsExportAndStartsBeforeEveryIdWithoutCursor() {
        var cursor = ExportCursor.encode("export-a", LAST);

        assertThat(ExportCursor.decode("export-a", cursor).after()).isEqualTo(LAST);
        assertThat(ExportCursor.decode("export-a", null).after()).isEqualTo(ExportCursor.START);
        assertThat(cursor).doesNotContain(LAST.toString());
    }

    @Test
    void startPrecedesIdsWithLowHighBitInPostgresUnsignedOrder() {
        // PostgreSQL compares UUID bytes unsigned; Java's signed minimum would skip ids starting 0-7.
        assertThat(ExportCursor.START.toString()).isEqualTo("00000000-0000-0000-0000-000000000000");
    }

    @Test
    void rejectsCursorOfAnotherExportAndMalformedCursor() {
        var cursor = ExportCursor.encode("export-a", LAST);

        assertThatThrownBy(() -> ExportCursor.decode("export-b", cursor)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExportCursor.decode("export-a", "not base64 !"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
