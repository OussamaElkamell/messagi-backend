package com.universal.messenger.realtime;

/** What clients receive on a STOMP destination: {@code {"type": "message.created", "data": {...}}}. */
public record RealtimeEvent(String type, Object data) {
}
