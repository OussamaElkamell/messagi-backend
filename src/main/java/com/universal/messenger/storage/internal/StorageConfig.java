package com.universal.messenger.storage.internal;

import com.universal.messenger.shared.AppProperties;
import com.universal.messenger.storage.ObjectStorage;
import com.universal.messenger.storage.StorageProperties;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration
class StorageConfig {

    @Bean
    @ConditionalOnProperty(name = "app.storage.provider", havingValue = "s3")
    ObjectStorage s3ObjectStorage(StorageProperties props) {
        return new S3ObjectStorage(props.s3());
    }

    @Bean
    @ConditionalOnProperty(name = "app.storage.provider", havingValue = "local")
    LocalObjectStorage localObjectStorage(StorageProperties props, AppProperties app, JsonMapper json) {
        return new LocalObjectStorage(Path.of(props.local().directory()), props.local().publicBaseUrl(),
                new LocalSignedUrls(signingKey(app), json));
    }

    /** A key dedicated to storage grants, derived from the JWT secret so no extra secret is needed. */
    private static byte[] signingKey(AppProperties app) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(app.jwt().secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal("universal-messenger/local-storage-grants".getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }
}
