package com.payflow.common.web;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque keyset cursor shared by every paginated endpoint (FR-2.6, FR-3.8):
 * encodes (created_at, id) so pages are stable under concurrent inserts.
 */
public final class PageCursor {

    private PageCursor() {
    }

    public record Cursor(Instant createdAt, UUID id) {
    }

    public static String encode(Instant createdAt, UUID id) {
        return Base64.getUrlEncoder().encodeToString(
                (createdAt + "|" + id).getBytes(StandardCharsets.UTF_8));
    }

    public static Cursor decode(String value) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
            String[] parts = raw.split("\\|", 2);
            return new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException
                 | DateTimeParseException e) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                    "cursor is not a valid page cursor");
        }
    }
}
