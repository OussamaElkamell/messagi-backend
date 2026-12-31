package com.universal.messenger.push;

import java.time.Duration;

/**
 * What a device shows. {@code type} tells the service worker how to present it; notifications with
 * the same {@code tag} replace each other. {@code ttl} is how long the push service keeps it for a
 * device that is off. {@code topic}, when set, also replaces an undelivered push of that topic.
 */
public record PushMessage(String type, String title, String body, String url, String tag, Duration ttl, boolean urgent,
        String topic) {
}
