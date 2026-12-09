package com.payflow.tenancy.mail;

/**
 * Outbound mail port. Two adapters exist:
 * - LoggingMailSender: default — prints the mail to the log for local runs
 *   and the E2E smoke (no SMTP needed).
 * - SmtpMailSender: selected with payflow.mail.mode=smtp for real deployments.
 */
public interface MailSender {

    void send(String to, String subject, String body);
}
