package com.bs.approval.presentation.travel;

import com.bs.approval.application.travel.ApprovalService;
import com.bs.approval.domain.travel.ApprovalStore;
import com.bs.approval.shared.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("mysql")
public class ApprovalController {
    private final ApprovalService service;

    public ApprovalController(ApprovalService service) { this.service = service; }

    @GetMapping("/api/v1/tasks")
    public ApiResponse<ApprovalService.Page<ApprovalStore.TaskView>> tasks(Authentication actor,
            @RequestParam(defaultValue = "PENDING") String box, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ok(service.tasks(session(actor), actor.getName(), box, page, size));
    }

    @GetMapping("/api/v1/tasks/{id}")
    public ApiResponse<ApprovalStore.TaskView> task(Authentication actor, @PathVariable String id) {
        return ok(service.task(session(actor), actor.getName(), id));
    }

    @PostMapping("/api/v1/tasks/{id}/approve")
    public ApiResponse<ApprovalStore.Result> approve(Authentication actor, @PathVariable String id,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody DecisionRequest request) {
        return decide(actor, id, key, request, ApprovalStore.Action.APPROVE);
    }

    @PostMapping("/api/v1/tasks/{id}/reject")
    public ApiResponse<ApprovalStore.Result> reject(Authentication actor, @PathVariable String id,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody DecisionRequest request) {
        return decide(actor, id, key, request, ApprovalStore.Action.REJECT);
    }

    @PostMapping({"/api/v1/applications/travel/{id}/withdraw", "/api/v1/applications/{id}/withdraw"})
    public ApiResponse<ApprovalStore.Result> withdraw(Authentication actor, @PathVariable String id,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody WithdrawRequest request) {
        return ok(service.withdraw(session(actor), actor.getName(), id, request.expectedVersion(), request.comment(), key));
    }

    @GetMapping({"/api/v1/applications/travel/{id}/history", "/api/v1/applications/{id}/history"})
    public ApiResponse<ApprovalService.Page<ApprovalStore.History>> history(Authentication actor, @PathVariable String id,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(service.history(session(actor), actor.getName(), id, page, size));
    }

    private ApiResponse<ApprovalStore.Result> decide(Authentication actor, String id, String key,
            DecisionRequest request, ApprovalStore.Action action) {
        return ok(service.decide(session(actor), actor.getName(), id, action,
                request.expectedVersion(), request.expectedTaskVersion(), request.comment(), key));
    }

    private static String session(Authentication actor) { return (String) actor.getDetails(); }
    private static <T> ApiResponse<T> ok(T data) { return ApiResponse.success(data, UUID.randomUUID().toString()); }
    public record DecisionRequest(@NotNull Long expectedVersion, @NotNull Long expectedTaskVersion, @Size(max = 1000) String comment) {}
    public record WithdrawRequest(@NotNull Long expectedVersion, @Size(max = 1000) String comment) {}
}
