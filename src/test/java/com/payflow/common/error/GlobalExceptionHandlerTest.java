package com.payflow.common.error;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.HttpRequestMethodNotSupportedException;

import java.time.format.DateTimeParseException;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private final MockHttpServletRequest request =
            new MockHttpServletRequest("GET", "/v1/wallets/bad/ledger");

    @Test
    void unsupportedMethodRemains405() {
        ResponseEntity<ProblemDetail> response = handler.methodNotAllowed(
                new HttpRequestMethodNotSupportedException("PUT"), request);

        assertThat(response.getStatusCode().value()).isEqualTo(405);
        assertThat(response.getBody().getProperties().get("code"))
                .isEqualTo("METHOD_NOT_ALLOWED");
    }

    @Test
    void malformedDateParameterRemains400() {
        ResponseEntity<ProblemDetail> response = handler.invalidParameter(
                new DateTimeParseException("invalid date", "not-a-date", 0), request);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().getProperties().get("code"))
                .isEqualTo("VALIDATION_FAILED");
    }

    @Test
    void missingRequiredParameterRemains400() {
        ResponseEntity<ProblemDetail> response = handler.invalidParameter(
                new MissingServletRequestParameterException("id", "UUID"), request);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().getProperties().get("code"))
                .isEqualTo("VALIDATION_FAILED");
    }
}
