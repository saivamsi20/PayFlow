package com.payflow.tenancy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.payflow.common.error.ApiProblemException;
import com.payflow.security.ApiKeyAuthenticator;
import com.payflow.security.AuthHeaders;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;

/**
 * NFR 7.4: the plaintext API key never appears in any log line, no matter
 * which lifecycle operation runs (FR-1.6).
 */
class ApiKeyLogScrubbingTest {

    private final ApiKeyRepository repositories = mock(ApiKeyRepository.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ApiKeyService service = new ApiKeyService(repositories, redis);
    private final ApiKeyAuthenticator authenticator = new ApiKeyAuthenticator(service, redis);

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @AfterEach
    void detach() {
        appender.stop();
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME))
                .detachAppender(appender);
    }

    private void captureAllLogs() {
        appender.setContext((ch.qos.logback.classic.LoggerContext) LoggerFactory.getILoggerFactory());
        appender.start();
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME))
                .addAppender(appender);
    }

    @Test
    void plaintextKeysNeverReachTheLogs() {
        captureAllLogs();
        var created = service.create(UUID.randomUUID(), ApiKey.Type.SECRET);
        String plaintext = created.fullKey();

        // every lifecycle path runs; the mocked repository makes some of them fail,
        // which is exactly when careless error handling would leak secrets
        assertThatCode(() -> authenticator.authenticate(plaintext))
                .isInstanceOf(ApiProblemException.class);   // unknown key under the mock
        assertThatCode(() -> service.expireOverdue()).doesNotThrowAnyException();
        assertThatCode(() -> service.byHash(AuthHeaders.sha256Hex(plaintext)))
                .doesNotThrowAnyException();

        String fragment = plaintext.substring(4);
        assertThat(appender.list)
                .as("captured log lines")
                .allSatisfy(event -> assertThat(event.getFormattedMessage())
                        .doesNotContain(plaintext)
                        .doesNotContain(fragment)
                        .doesNotContain(AuthHeaders.sha256Hex(plaintext)));
    }
}
