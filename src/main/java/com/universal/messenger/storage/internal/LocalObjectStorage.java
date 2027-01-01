package com.universal.messenger.storage.internal;

import com.universal.messenger.storage.ObjectStorage;
import com.universal.messenger.storage.StoredObject;
import com.universal.messenger.storage.UploadTarget;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * Development storage on the local disk. URLs point at {@link LocalStorageController} on the
 * API itself (same origin as the app through the proxy) and carry an HMAC-signed grant.
 */
class LocalObjectStorage implements ObjectStorage {

    static final String URL_PREFIX = "/api/v1/storage/local/";

    private final Path root;
    private final String urlPrefix;
    private final LocalSignedUrls signer;

    LocalObjectStorage(Path root, String publicBaseUrl, LocalSignedUrls signer) {
        this.root = root.toAbsolutePath().normalize();
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim().replaceAll("/+$", "");
        this.urlPrefix = base + URL_PREFIX;
        this.signer = signer;
        try {
            Files.createDirectories(this.root);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot create storage directory " + this.root, e);
        }
    }

    @Override
    public UploadTarget presignUpload(String key, String contentType, long size, Duration ttl) {
        Instant expiresAt = Instant.now().plus(ttl);
        String token = signer.sign(new LocalSignedUrls.Grant(LocalSignedUrls.PUT, key, expiresAt, contentType, size, null));
        return new UploadTarget("PUT", urlPrefix + token, Map.of("Content-Type", contentType), expiresAt);
    }

    @Override
    public String presignDownload(String key, String fileName, String contentType, boolean inline, Duration ttl) {
        String token = signer.sign(new LocalSignedUrls.Grant(LocalSignedUrls.GET, key, Instant.now().plus(ttl), contentType,
                null, LocalSignedUrls.disposition(inline, fileName)));
        return urlPrefix + token;
    }

    @Override
    public Optional<StoredObject> stat(String key) {
        Path file = resolve(key);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(new StoredObject(Files.size(file), null));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public byte[] readHead(String key, int length) {
        try (InputStream in = Files.newInputStream(resolve(key))) {
            return in.readNBytes(length);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void copy(String fromKey, String toKey) {
        Path target = resolve(toKey);
        try {
            Files.createDirectories(target.getParent());
            Files.copy(resolve(fromKey), target);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void delete(String key) {
        try {
            Files.deleteIfExists(resolve(key));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Maps a key to a file strictly inside the storage root (keys are server-generated, but never trust a path). */
    Path resolve(String key) {
        Path file = root.resolve(key).normalize();
        if (!file.startsWith(root) || file.equals(root)) {
            throw new IllegalArgumentException("Invalid storage key");
        }
        return file;
    }

    LocalSignedUrls signer() {
        return signer;
    }
}
