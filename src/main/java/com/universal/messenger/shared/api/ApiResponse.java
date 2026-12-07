package com.universal.messenger.shared.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

/**
 * Envelope for every successful JSON response: {@code {"data": ..., "meta": {...}}}.
 * Errors use RFC 9457 problem details instead (see {@code GlobalExceptionHandler}).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(T data, Map<String, Object> meta) {

    public static <T> ApiResponse<T> of(T data) {
        return new ApiResponse<>(data, null);
    }

    public static <T> ApiResponse<T> of(T data, Map<String, Object> meta) {
        return new ApiResponse<>(data, meta);
    }
}
