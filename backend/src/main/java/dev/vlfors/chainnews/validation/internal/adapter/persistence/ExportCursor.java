package dev.vlfors.chainnews.validation.internal.adapter.persistence;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

/** Opaque cursor bound to one export: a cursor of another export is rejected. */
record ExportCursor(String exportId, UUID after) {
    /** PostgreSQL orders UUIDs as unsigned bytes, so the nil UUID (not Java's signed minimum) precedes every id. */
    static final UUID START = new UUID(0, 0);

    static ExportCursor decode(String exportId, String cursor) {
        if (cursor == null) return new ExportCursor(exportId, START);
        String[] parts;
        try {
            parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("/", -1);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("malformed export cursor");
        }
        if (parts.length != 2 || !parts[0].equals(exportId)) {
            throw new IllegalArgumentException("cursor does not belong to export " + exportId);
        }
        return new ExportCursor(exportId, UUID.fromString(parts[1]));
    }

    static String encode(String exportId, UUID after) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString((exportId + "/" + after).getBytes(StandardCharsets.UTF_8));
    }
}
