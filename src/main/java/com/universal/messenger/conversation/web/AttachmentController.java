package com.universal.messenger.conversation.web;

import com.universal.messenger.conversation.internal.AttachmentKind;
import com.universal.messenger.conversation.internal.AttachmentService;
import com.universal.messenger.conversation.internal.AttachmentService.Prepared;
import com.universal.messenger.conversation.internal.AttachmentService.SharedPage;
import com.universal.messenger.conversation.internal.AttachmentService.Voice;
import com.universal.messenger.conversation.internal.Views.AttachmentView;
import com.universal.messenger.shared.api.ApiResponse;
import com.universal.messenger.shared.security.AuthUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Attachments")
class AttachmentController {

    private final AttachmentService attachments;

    AttachmentController(AttachmentService attachments) {
        this.attachments = attachments;
    }

    @PostMapping("/conversations/{conversationId}/attachments")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Start an upload: returns the attachment and a signed URL to PUT the bytes to")
    ApiResponse<Prepared> prepare(AuthUser user, @PathVariable UUID conversationId, @Valid @RequestBody PrepareRequest body) {
        return ApiResponse.of(attachments.prepare(user.id(), conversationId, body.fileName(), body.contentType(), body.size(),
                body.width(), body.height(),
                body.voice() == null ? null : new Voice(body.voice().durationMs(), body.voice().waveform())));
    }

    @PostMapping("/attachments/{attachmentId}/complete")
    @Operation(summary = "Finish an upload: the stored file is verified, then it can be sent in a message")
    ApiResponse<AttachmentView> complete(AuthUser user, @PathVariable UUID attachmentId) {
        return ApiResponse.of(attachments.complete(user.id(), attachmentId));
    }

    @GetMapping("/conversations/{conversationId}/attachments")
    @Operation(summary = "Files shared in a conversation, newest first")
    ApiResponse<List<AttachmentView>> shared(AuthUser user, @PathVariable UUID conversationId,
            @RequestParam(required = false) Set<AttachmentKind> kinds, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "30") int limit) {
        SharedPage page = attachments.shared(user.id(), conversationId, kinds, cursor, limit);
        Map<String, Object> meta = new HashMap<>();
        meta.put("nextCursor", page.nextCursor());
        return ApiResponse.of(page.attachments(), meta);
    }

    record PrepareRequest(@NotBlank @Size(max = 255) String fileName, @NotBlank @Size(max = 127) String contentType,
            @NotNull @Positive Long size, Integer width, Integer height, @Valid VoiceRequest voice) {
    }

    /** Sent for voice messages only. */
    record VoiceRequest(@NotNull @Positive @Max(3_600_000) Integer durationMs,
            @NotNull @Pattern(regexp = "^[0-9]{1,64}$", message = "must be 1-64 digits") String waveform) {
    }
}
