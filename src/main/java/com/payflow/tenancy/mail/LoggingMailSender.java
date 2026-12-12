package com.payflow.tenancy.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Development adapter that records only that mail delivery was skipped. */
public class LoggingMailSender implements MailSender {

    private static final Logger log = LoggerFactory.getLogger("payflow.mail.DEV");

    @Override
    public void send(String to, String subject, String body) {
        log.warn("DEV MAIL (payflow.mail.mode=log — message not delivered)");
    }
}
