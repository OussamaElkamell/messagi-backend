package com.universal.messenger.storage.internal;

import com.universal.messenger.storage.ObjectStorage;
import com.universal.messenger.storage.StorageProperties;
import com.universal.messenger.storage.StoredObject;
import com.universal.messenger.storage.UploadTarget;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** S3 / MinIO storage with presigned PUT and GET URLs. */
class S3ObjectStorage implements ObjectStorage, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(S3ObjectStorage.class);

    private final S3Client client;
    private final S3Presigner presigner;
    private final String bucket;

    S3ObjectStorage(StorageProperties.S3 config) {
        if (config.bucket() == null || config.bucket().isBlank()) {
            throw new IllegalStateException("app.storage.s3.bucket (S3_BUCKET) must be set when the S3 provider is used");
        }
        this.bucket = config.bucket();
        Region region = Region.of(blankToDefault(config.region(), "us-east-1"));
        AwsCredentialsProvider credentials = isBlank(config.accessKey())
                ? DefaultCredentialsProvider.builder().build()
                : StaticCredentialsProvider.create(AwsBasicCredentials.create(config.accessKey(), config.secretKey()));
        S3Configuration s3Config = S3Configuration.builder().pathStyleAccessEnabled(config.pathStyle()).build();

        var clientBuilder = S3Client.builder().region(region).credentialsProvider(credentials).serviceConfiguration(s3Config);
        if (!isBlank(config.endpoint())) {
            clientBuilder.endpointOverride(URI.create(config.endpoint()));
        }
        this.client = clientBuilder.build();

        var presignerBuilder = S3Presigner.builder().region(region).credentialsProvider(credentials).serviceConfiguration(s3Config);
        String browserEndpoint = blankToDefault(config.publicEndpoint(), config.endpoint());
        if (!isBlank(browserEndpoint)) {
            presignerBuilder.endpointOverride(URI.create(browserEndpoint));
        }
        this.presigner = presignerBuilder.build();

        if (config.createBucket()) {
            createBucketIfMissing();
        }
    }

    @Override
    public UploadTarget presignUpload(String key, String contentType, long size, Duration ttl) {
        var presigned = presigner.presignPutObject(p -> p.signatureDuration(ttl)
                .putObjectRequest(r -> r.bucket(bucket).key(key).contentType(contentType).contentLength(size)));
        return new UploadTarget("PUT", presigned.url().toString(), Map.of("Content-Type", contentType),
                Instant.now().plus(ttl));
    }

    @Override
    public String presignDownload(String key, String fileName, String contentType, boolean inline, Duration ttl) {
        String disposition = LocalSignedUrls.disposition(inline, fileName);
        return presigner.presignGetObject(p -> p.signatureDuration(ttl)
                        .getObjectRequest(r -> r.bucket(bucket).key(key)
                                .responseContentType(contentType)
                                .responseContentDisposition(disposition)))
                .url().toString();
    }

    @Override
    public Optional<StoredObject> stat(String key) {
        try {
            HeadObjectResponse head = client.headObject(r -> r.bucket(bucket).key(key));
            return Optional.of(new StoredObject(head.contentLength(), head.contentType()));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            throw e;
        }
    }

    @Override
    public byte[] readHead(String key, int length) {
        ResponseBytes<GetObjectResponse> bytes = client.getObjectAsBytes(r -> r.bucket(bucket).key(key)
                .range("bytes=0-" + (length - 1)));
        return bytes.asByteArray();
    }

    @Override
    public void copy(String fromKey, String toKey) {
        client.copyObject(r -> r.sourceBucket(bucket).sourceKey(fromKey).destinationBucket(bucket).destinationKey(toKey));
    }

    @Override
    public void delete(String key) {
        client.deleteObject(r -> r.bucket(bucket).key(key));
    }

    @Override
    public void close() {
        presigner.close();
        client.close();
    }

    private void createBucketIfMissing() {
        try {
            client.headBucket(r -> r.bucket(bucket));
        } catch (S3Exception e) {
            if (e.statusCode() != 404) {
                throw e;
            }
            client.createBucket(r -> r.bucket(bucket));
            log.info("Created storage bucket {}", bucket);
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String blankToDefault(String s, String fallback) {
        return isBlank(s) ? fallback : s;
    }
}
