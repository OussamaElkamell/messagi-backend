package com.universal.messenger.conversation.internal;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/** {@code app.attachments.*}: upload limits and signed-URL lifetimes. */
@Validated
@ConfigurationProperties(prefix = "app.attachments")
public record AttachmentProperties(
        @NotNull DataSize maxSize,
        @NotNull DataSize maxImageSize,
        @NotNull Duration uploadUrlTtl,
        @NotNull Duration downloadUrlTtl) {
}
