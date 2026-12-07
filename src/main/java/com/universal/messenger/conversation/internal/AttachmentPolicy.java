package com.universal.messenger.conversation.internal;

import com.universal.messenger.shared.error.ApiException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import org.springframework.stereotype.Component;

/**
 * What may be uploaded: an allow-list of content types per kind, size limits, and a check
 * that the stored bytes really start with the signature of the declared type. Formats that
 * can carry script (SVG, HTML) are deliberately not allowed.
 */
@Component
class AttachmentPolicy {

    static final int SIGNATURE_BYTES = 16;

    private record Rule(AttachmentKind kind, Predicate<byte[]> signature) {
    }

    private static final Map<String, Rule> RULES = Map.ofEntries(
            Map.entry("image/jpeg", new Rule(AttachmentKind.IMAGE, b -> starts(b, 0xFF, 0xD8, 0xFF))),
            Map.entry("image/png", new Rule(AttachmentKind.IMAGE, b -> starts(b, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A))),
            Map.entry("image/gif", new Rule(AttachmentKind.IMAGE, b -> ascii(b, 0, "GIF87a") || ascii(b, 0, "GIF89a"))),
            Map.entry("image/webp", new Rule(AttachmentKind.IMAGE, b -> ascii(b, 0, "RIFF") && ascii(b, 8, "WEBP"))),
            Map.entry("video/mp4", new Rule(AttachmentKind.VIDEO, b -> ascii(b, 4, "ftyp"))),
            Map.entry("video/quicktime", new Rule(AttachmentKind.VIDEO, b -> ascii(b, 4, "ftyp") || ascii(b, 4, "moov") || ascii(b, 4, "wide"))),
            Map.entry("video/webm", new Rule(AttachmentKind.VIDEO, b -> starts(b, 0x1A, 0x45, 0xDF, 0xA3))),
            Map.entry("audio/mpeg", new Rule(AttachmentKind.AUDIO, b -> ascii(b, 0, "ID3") || (b.length > 1 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xE0) == 0xE0))),
            Map.entry("audio/mp4", new Rule(AttachmentKind.AUDIO, b -> ascii(b, 4, "ftyp"))),
            Map.entry("audio/ogg", new Rule(AttachmentKind.AUDIO, b -> ascii(b, 0, "OggS"))),
            Map.entry("audio/webm", new Rule(AttachmentKind.AUDIO, b -> starts(b, 0x1A, 0x45, 0xDF, 0xA3))),
            Map.entry("audio/wav", new Rule(AttachmentKind.AUDIO, b -> ascii(b, 0, "RIFF") && ascii(b, 8, "WAVE"))),
            Map.entry("application/pdf", new Rule(AttachmentKind.DOCUMENT, b -> ascii(b, 0, "%PDF-"))),
            Map.entry("text/plain", new Rule(AttachmentKind.DOCUMENT, AttachmentPolicy::looksLikeText)),
            Map.entry("text/csv", new Rule(AttachmentKind.DOCUMENT, AttachmentPolicy::looksLikeText)),
            Map.entry("application/zip", new Rule(AttachmentKind.DOCUMENT, AttachmentPolicy::zip)),
            Map.entry("application/vnd.openxmlformats-officedocument.wordprocessingml.document", new Rule(AttachmentKind.DOCUMENT, AttachmentPolicy::zip)),
            Map.entry("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", new Rule(AttachmentKind.DOCUMENT, AttachmentPolicy::zip)),
            Map.entry("application/vnd.openxmlformats-officedocument.presentationml.presentation", new Rule(AttachmentKind.DOCUMENT, AttachmentPolicy::zip)),
            Map.entry("application/msword", new Rule(AttachmentKind.DOCUMENT, AttachmentPolicy::ole)),
            Map.entry("application/vnd.ms-excel", new Rule(AttachmentKind.DOCUMENT, AttachmentPolicy::ole)),
            Map.entry("application/vnd.ms-powerpoint", new Rule(AttachmentKind.DOCUMENT, AttachmentPolicy::ole)));

    /** Aliases browsers send for the same formats. */
    private static final Map<String, String> ALIASES = Map.of(
            "image/jpg", "image/jpeg",
            "audio/x-wav", "audio/wav",
            "audio/wave", "audio/wav",
            "audio/mp3", "audio/mpeg",
            "audio/x-m4a", "audio/mp4",
            "application/x-zip-compressed", "application/zip");

    private final AttachmentProperties props;

    AttachmentPolicy(AttachmentProperties props) {
        this.props = props;
    }

    /** Normalizes the declared type and checks it and the size; returns the kind. */
    Accepted accept(String declaredContentType, long size) {
        String type = normalize(declaredContentType);
        Rule rule = RULES.get(type);
        if (rule == null) {
            throw ApiException.badRequest("unsupported_file_type", "This type of file can't be shared");
        }
        long max = rule.kind() == AttachmentKind.IMAGE ? props.maxImageSize().toBytes() : props.maxSize().toBytes();
        if (size <= 0 || size > max) {
            throw ApiException.badRequest("file_too_large",
                    "Files of this type can be at most " + (max / (1024 * 1024)) + " MB");
        }
        return new Accepted(type, rule.kind());
    }

    /** True when the first bytes of the stored object match the declared type. */
    boolean signatureMatches(String contentType, byte[] head) {
        Rule rule = RULES.get(contentType);
        return rule != null && head.length > 0 && rule.signature().test(head);
    }

    /** A display-safe file name: no paths, no control characters, bounded length. */
    static String sanitizeFileName(String name) {
        String base = name == null ? "" : name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}\"]", "").strip();
        if (base.isEmpty() || base.equals(".") || base.equals("..")) {
            base = "file";
        }
        return base.length() > 200 ? base.substring(base.length() - 200) : base;
    }

    static String normalize(String contentType) {
        if (contentType == null) {
            return "";
        }
        String type = contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        return ALIASES.getOrDefault(type, type);
    }

    static boolean inlineDisplay(AttachmentKind kind) {
        return kind != AttachmentKind.DOCUMENT;
    }

    record Accepted(String contentType, AttachmentKind kind) {
    }

    private static boolean starts(byte[] b, int... expected) {
        if (b.length < expected.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if ((b[i] & 0xFF) != expected[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean ascii(byte[] b, int offset, String expected) {
        byte[] e = expected.getBytes(StandardCharsets.US_ASCII);
        return b.length >= offset + e.length && Arrays.equals(b, offset, offset + e.length, e, 0, e.length);
    }

    private static boolean zip(byte[] b) {
        return starts(b, 'P', 'K', 0x03, 0x04);
    }

    private static boolean ole(byte[] b) {
        return starts(b, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1);
    }

    private static boolean looksLikeText(byte[] b) {
        for (byte x : b) {
            if (x == 0) {
                return false;
            }
        }
        return true;
    }
}
