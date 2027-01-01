package com.universal.messenger.storage;

import java.time.Duration;
import java.util.Optional;

/**
 * Object storage for user files (S3-compatible in production, local disk in development).
 * Callers own the keys; bytes never pass through the database. Browsers upload and download
 * directly with short-lived signed URLs, so the API never proxies large files from S3.
 */
public interface ObjectStorage {

    /** A URL the browser can PUT exactly {@code size} bytes of {@code contentType} to, until it expires. */
    UploadTarget presignUpload(String key, String contentType, long size, Duration ttl);

    /**
     * A URL that serves the object with the given type and file name. {@code inline} lets
     * browsers display media; anything else is served as a download.
     */
    String presignDownload(String key, String fileName, String contentType, boolean inline, Duration ttl);

    Optional<StoredObject> stat(String key);

    /** The first {@code length} bytes (fewer if the object is shorter), used to verify file signatures. */
    byte[] readHead(String key, int length);

    /** Copies an object to a new key without the bytes passing through the browser. */
    void copy(String fromKey, String toKey);

    void delete(String key);
}
