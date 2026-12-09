package com.payflow.tenancy.mail;

import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.Properties;

/**
 * SMTP adapter (payflow.mail.mode=smtp). Host, port and credentials come
 * from PAYFLOW_SMTP_* environment variables; STARTTLS is enforced when the
 * server supports it.
 */
public class SmtpMailSender implements MailSender {

    private final JavaMailSenderImpl delegate;
    private final String from;

    public SmtpMailSender(MailProperties props) {
        this.delegate = new JavaMailSenderImpl();
        delegate.setHost(props.smtpHost());
        delegate.setPort(props.smtpPort());
        if (props.smtpUsername() != null && !props.smtpUsername().isBlank()) {
            delegate.setUsername(props.smtpUsername());
            delegate.setPassword(props.smtpPassword());
        }
        Properties extra = delegate.getJavaMailProperties();
        extra.put("mail.smtp.auth", String.valueOf(props.smtpUsername() != null
                && !props.smtpUsername().isBlank()));
        extra.put("mail.smtp.starttls.enable", "true");
        this.from = props.from();
    }

    @Override
    public void send(String to, String subject, String body) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(subject);
        message.setText(body);
        delegate.send(message);
    }
}
