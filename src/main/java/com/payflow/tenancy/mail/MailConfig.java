package com.payflow.tenancy.mail;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Chooses the mail adapter: smtp when configured, log adapter otherwise. */
@Configuration
public class MailConfig {

    @Bean
    public MailSender mailSender(MailProperties properties) {
        return properties.smtp() ? new SmtpMailSender(properties) : new LoggingMailSender();
    }
}
