package com.universal.messenger.storage.internal;

import com.universal.messenger.shared.error.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.ContentDisposition;
import tools.jackson.databind.json.JsonMapper;

/**
 * Self-contained signed grants for the local storage endpoint, the local equivalent of S3
 * presigned URLs: {@code base64url(claims).base64url(HMAC-SHA256(claims))}. A grant names one
 * object, one operation and an expiry, so it can be handed to the browser safely.
 */
final class LocalSignedUrls {

    static final String PUT = "put";
    static final String GET = "get";

    private final byte[] key;
    private final JsonMapper json;

    LocalSignedUrls(byte[] key, JsonMapper json) {
        this.key = key.clone();
        this.json = json;
    }

    String sign(Grant grant) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("op", grant.op());
        claims.put("key", grant.key());
        claims.put("exp", grant.expiresAt().getEpochSecond());
        claims.put("ct", grant.contentType());
        if (grant.size() != null) {
            claims.put("size", grant.size());
        }
        if (grant.disposition() != null) {
            claims.put("cd", grant.disposition());
        }
        String payload = b64(json.writeValueAsBytes(claims));
        return payload + "." + b64(hmac(payload));
    }

    /** Verifies signature, operation and expiry; any failure is reported the same way. */
    Grant verify(String token, String expectedOp) {
        int dot = token.indexOf('.');
        if (dot <= 0 || !MessageDigest.isEqual(hmac(token.substring(0, dot)), decode(token.substring(dot + 1)))) {
            throw invalid();
        }
        Map<?, ?> claims;
        try {
            claims = json.readValue(decode(token.substring(0, dot)), Map.class);
        } catch (RuntimeException e) {
            throw invalid();
        }
        Instant expiresAt = Instant.ofEpochSecond(((Number) claims.get("exp")).longValue());
        if (!expectedOp.equals(claims.get("op")) || Instant.now().isAfter(expiresAt)) {
            throw invalid();
        }
        Object size = claims.get("size");
        return new Grant((String) claims.get("op"), (String) claims.get("key"), expiresAt, (String) claims.get("ct"),
                size == null ? null : ((Number) size).longValue(), (String) claims.get("cd"));
    }

    /** RFC 6266 Content-Disposition with a UTF-8 file name. */
    static String disposition(boolean inline, String fileName) {
        ContentDisposition.Builder builder = inline ? ContentDisposition.inline() : ContentDisposition.attachment();
        return builder.filename(fileName, StandardCharsets.UTF_8).build().toString();
    }

    private byte[] hmac(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String b64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] decode(String s) {
        try {
            return Base64.getUrlDecoder().decode(s);
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
    }

    private static ApiException invalid() {
        return ApiException.forbidden("invalid_signature", "This link is invalid or has expired");
    }

    record Grant(String op, String key, Instant expiresAt, String contentType, Long size, String disposition) {
    }
}
