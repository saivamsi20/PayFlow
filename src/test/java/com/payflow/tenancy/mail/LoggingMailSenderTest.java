package com.payflow.tenancy.mail;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;

class LoggingMailSenderTest {

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @AfterEach
    void detach() {
        appender.stop();
        root.detachAppender(appender);
    }

    @Test
    void doesNotWriteRecipientOrMessageContentsToLogs() {
        appender.setContext((ch.qos.logback.classic.LoggerContext) LoggerFactory.getILoggerFactory());
        appender.start();
        root.addAppender(appender);

        new LoggingMailSender().send("person@example.com", "Reset your password",
                "OTP 583921; reset token sensitive-link-token");

        assertThat(appender.list).hasSize(1);
        assertThat(appender.list.get(0).getFormattedMessage())
                .contains("message not delivered")
                .doesNotContain("person@example.com", "Reset your password",
                        "583921", "sensitive-link-token");
    }
}
