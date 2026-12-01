package com.bs.approval.presentation.travel;

import com.bs.approval.application.travel.ApprovalService;
import com.bs.approval.application.travel.NotificationService;
import com.bs.approval.domain.travel.ApprovalStore;
import com.bs.approval.shared.ApiResponse;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("mysql")
public class NotificationController {
    private final NotificationService service;

    public NotificationController(NotificationService service) { this.service = service; }

    @GetMapping("/api/v1/notifications")
    public ApiResponse<ApprovalService.Page<ApprovalStore.Notification>> list(Authentication actor,
            @RequestParam(defaultValue = "false") boolean unreadOnly, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ok(service.list(session(actor), actor.getName(), unreadOnly, page, size));
    }

    @GetMapping("/api/v1/notifications/unread-count")
    public ApiResponse<Count> count(Authentication actor) {
        return ok(new Count(service.unreadCount(session(actor), actor.getName())));
    }

    @PostMapping("/api/v1/notifications/{id}/read")
    public ApiResponse<ReadResult> read(Authentication actor, @PathVariable String id) {
        return ok(new ReadResult(id, service.markRead(session(actor), actor.getName(), id)));
    }

    private static String session(Authentication actor) { return (String) actor.getDetails(); }
    private static <T> ApiResponse<T> ok(T data) { return ApiResponse.success(data, UUID.randomUUID().toString()); }
    public record Count(long count) {}
    public record ReadResult(String id, Instant readAt) {}
}
