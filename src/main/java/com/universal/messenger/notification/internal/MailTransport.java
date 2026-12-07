package com.universal.messenger.notification.internal;

/** Delivers a rendered email. Future transports (SES, Postmark, ...) implement this. */
public interface MailTransport {

    void send(EmailMessage message) throws Exception;
}
