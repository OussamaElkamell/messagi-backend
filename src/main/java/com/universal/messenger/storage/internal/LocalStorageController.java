package com.universal.messenger.storage.internal;

import com.universal.messenger.shared.error.ApiException;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Serves the signed URLs of {@link LocalObjectStorage}. Authorization is the signed grant
 * itself (like an S3 presigned URL), so these routes are public in the security config.
 */
@Hidden
@RestController
@RequestMapping(LocalObjectStorage.URL_PREFIX)
@ConditionalOnProperty(name = "app.storage.provider", havingValue = "local")
class LocalStorageController {

    private final LocalObjectStorage storage;

    LocalStorageController(LocalObjectStorage storage) {
        this.storage = storage;
    }

    @PutMapping("{token}")
    ResponseEntity<Void> upload(@PathVariable String token, HttpServletRequest request) throws IOException {
        LocalSignedUrls.Grant grant = storage.signer().verify(token, LocalSignedUrls.PUT);
        String contentType = request.getContentType();
        if (contentType == null || !MediaType.parseMediaType(contentType).equalsTypeAndSubtype(MediaType.parseMediaType(grant.contentType()))) {
            throw ApiException.badRequest("content_type_mismatch", "The file type does not match the upload request");
        }
        long expected = grant.size();
        if (request.getContentLengthLong() >= 0 && request.getContentLengthLong() != expected) {
            throw ApiException.badRequest("size_mismatch", "The file size does not match the upload request");
        }
        Path target = storage.resolve(grant.key());
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), ".upload-", ".part");
        try {
            long written = copyAtMost(request.getInputStream(), temp, expected);
            if (written != expected) {
                throw ApiException.badRequest("size_mismatch", "The file size does not match the upload request");
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
        return ResponseEntity.ok().build();
    }

    @GetMapping("{token}")
    ResponseEntity<Resource> download(@PathVariable String token) {
        LocalSignedUrls.Grant grant = storage.signer().verify(token, LocalSignedUrls.GET);
        Path file = storage.resolve(grant.key());
        if (!Files.isRegularFile(file)) {
            throw ApiException.notFound("file_not_found", "File not found");
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(grant.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, grant.disposition())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; img-src 'self'; media-src 'self'; style-src 'unsafe-inline'; sandbox")
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(new FileSystemResource(file));
    }

    /** Copies up to {@code limit + 1} bytes so an oversized body is detected without filling the disk. */
    private static long copyAtMost(InputStream in, Path target, long limit) throws IOException {
        long total = 0;
        byte[] buffer = new byte[64 * 1024];
        try (OutputStream out = Files.newOutputStream(target)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > limit) {
                    return total;
                }
                out.write(buffer, 0, read);
            }
        }
        return total;
    }

}
