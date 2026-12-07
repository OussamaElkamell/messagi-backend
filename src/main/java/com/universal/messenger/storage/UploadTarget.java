package com.universal.messenger.storage;

import java.time.Instant;
import java.util.Map;

/** Where and how the browser must send the bytes: method, URL and the exact headers to include. */
public record UploadTarget(String method, String url, Map<String, String> headers, Instant expiresAt) {
}
