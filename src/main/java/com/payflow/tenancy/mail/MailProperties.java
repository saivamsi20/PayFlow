package com.payflow.tenancy.mail;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * payflow.mail.* settings. mode=log (default) prints reset mails to the log
 * (local runs, CI smoke); mode=smtp delivers through real SMTP. The link in
 * a reset mail points at frontend-base-url so the console can host the
 * reset page.
 */
@ConfigurationProperties(prefix = "payflow.mail")
public record MailProperties(String mode, String from, String frontendBaseUrl,
                             String smtpHost, Integer smtpPort,
                             String smtpUsername, String smtpPassword) {

    public MailProperties {
        if (mode == null || mode.isBlank()) {
            mode = "log";
        }
        if (from == null || from.isBlank()) {
            from = "no-reply@payflow.test";
        }
        if (frontendBaseUrl == null || frontendBaseUrl.isBlank()) {
            frontendBaseUrl = "http://localhost:3000";
        }
        if (smtpPort == null) {
            smtpPort = 587;
        }
    }

    public boolean smtp() {
        return "smtp".equalsIgnoreCase(mode);
    }
}
