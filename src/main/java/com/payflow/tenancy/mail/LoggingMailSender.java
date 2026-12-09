package com.payflow.tenancy.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Default adapter: delivers mail into the application log. Used for local
 * runs and CI smoke tests where no SMTP server exists — the OTP and reset
 * link are read straight from backend-run.log. Never select this mode in
 * production: reset secrets must go to the user's inbox, not to logs.
 */
public class LoggingMailSender implements MailSender {

    private static final Logger log = LoggerFactory.getLogger("payflow.mail.DEV");

    @Override
    public void send(String to, String subject, String body) {
        log.warn("DEV MAIL (payflow.mail.mode=log — not for production)\n"
                        + "to: {}\nsubject: {}\n-----\n{}\n-----",
                to, subject, body);
    }
}
