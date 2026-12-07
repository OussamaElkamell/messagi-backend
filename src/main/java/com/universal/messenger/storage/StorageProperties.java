package com.universal.messenger.storage;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** {@code app.storage.*}: which backend stores files and how to reach it. */
@Validated
@ConfigurationProperties(prefix = "app.storage")
public record StorageProperties(@NotNull Provider provider, @Valid @NotNull Local local, @Valid @NotNull S3 s3) {

    public enum Provider { LOCAL, S3 }

    /**
     * Files under {@code directory}, served by the API through HMAC-signed URLs. Fine for a single
     * server (keep the directory on a persistent volume and back it up); use S3 to scale out.
     * {@code publicBaseUrl}: the API's public URL when browsers load the web app from another origin.
     */
    public record Local(@NotBlank String directory, String publicBaseUrl) {
    }

    /**
     * Any S3-compatible service. {@code endpoint} is how the API reaches it; {@code publicEndpoint}
     * is how browsers reach it (they differ in Docker: http://minio:9000 vs http://localhost:9000).
     * Leave both empty for AWS.
     */
    public record S3(
            String bucket,
            String region,
            String endpoint,
            String publicEndpoint,
            String accessKey,
            String secretKey,
            boolean pathStyle,
            boolean createBucket) {
    }
}
