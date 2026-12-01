package com.bs.approval.presentation.travel;

import com.bs.approval.application.travel.AttachmentService;
import com.bs.approval.domain.travel.Attachment;
import com.bs.approval.domain.travel.StorageFailure;
import com.bs.approval.shared.ApiResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@Profile("mysql")
public class AttachmentController {
    private final AttachmentService service;

    public AttachmentController(AttachmentService service) { this.service = service; }

    @PostMapping(value = {"/api/v1/applications/travel/{id}/attachments", "/api/v1/applications/{id}/attachments"}, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<AttachmentService.Uploaded>> upload(Authentication actor, @PathVariable String id,
            @RequestParam long expectedVersion, @RequestPart("file") MultipartFile file) {
        try {
            return ResponseEntity.status(201).body(ok(service.upload(session(actor), actor.getName(), id,
                    expectedVersion, file.getOriginalFilename(), file.getContentType(), file.getBytes())));
        } catch (IOException failure) { throw new StorageFailure(failure); }
    }

    @GetMapping({"/api/v1/applications/travel/{id}/attachments", "/api/v1/applications/{id}/attachments"})
    public ApiResponse<List<Attachment>> list(Authentication actor, @PathVariable String id) {
        return ok(service.list(session(actor), actor.getName(), id));
    }

    @DeleteMapping({"/api/v1/applications/travel/{id}/attachments/{attachmentId}", "/api/v1/applications/{id}/attachments/{attachmentId}"})
    public ApiResponse<VersionResponse> remove(Authentication actor, @PathVariable String id,
            @PathVariable String attachmentId, @RequestParam long expectedVersion) {
        return ok(new VersionResponse(service.remove(session(actor), actor.getName(), id, attachmentId, expectedVersion)));
    }

    @GetMapping("/api/v1/attachments/{id}/content")
    public ResponseEntity<byte[]> content(Authentication actor, @PathVariable String id,
            @RequestParam(defaultValue = "false") boolean preview) {
        var download = service.download(session(actor), actor.getName(), id);
        var file = download.attachment();
        var disposition = (preview ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(file.originalName(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.contentType()))
                .contentLength(file.sizeBytes()).header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff").header("Content-Security-Policy", "sandbox; default-src 'none'")
                .header(HttpHeaders.CACHE_CONTROL, "no-store").body(download.content());
    }

    private static String session(Authentication actor) { return (String) actor.getDetails(); }
    private static <T> ApiResponse<T> ok(T value) { return ApiResponse.success(value, UUID.randomUUID().toString()); }
    public record VersionResponse(long version) {}
}
