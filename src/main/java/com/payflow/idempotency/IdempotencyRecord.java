package com.payflow.idempotency;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Redis record at idem:{organization_id}:{key} (FR-4.2): IN_PROGRESS lives
 * 30 s, COMPLETED (with the cached response) lives 24 h.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class IdempotencyRecord {

    public enum Status { IN_PROGRESS, COMPLETED }

    private Status status;
    private String fingerprint;
    private int responseStatus;
    private String contentType;
    private String responseBody;

    public static IdempotencyRecord inProgress(String fingerprint) {
        IdempotencyRecord r = new IdempotencyRecord();
        r.status = Status.IN_PROGRESS;
        r.fingerprint = fingerprint;
        return r;
    }

    public static IdempotencyRecord completed(String fingerprint, int responseStatus,
                                              String contentType, String responseBody) {
        IdempotencyRecord r = new IdempotencyRecord();
        r.status = Status.COMPLETED;
        r.fingerprint = fingerprint;
        r.responseStatus = responseStatus;
        r.contentType = contentType;
        r.responseBody = responseBody;
        return r;
    }

    public Status getStatus() {
        return status;
    }

    public String getFingerprint() {
        return fingerprint;
    }

    public int getResponseStatus() {
        return responseStatus;
    }

    public String getContentType() {
        return contentType;
    }

    public String getResponseBody() {
        return responseBody;
    }
}
