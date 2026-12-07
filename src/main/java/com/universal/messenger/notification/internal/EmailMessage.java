package com.universal.messenger.notification.internal;

/** {@code tag} groups emails by kind in the provider's statistics (may be null). */
public record EmailMessage(String to, String subject, String textBody, String htmlBody, String tag) {
}
