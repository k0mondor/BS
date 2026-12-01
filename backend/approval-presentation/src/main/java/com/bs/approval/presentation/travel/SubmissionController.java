package com.bs.approval.presentation.travel;

import com.bs.approval.application.travel.SubmissionService;
import com.bs.approval.domain.travel.WorkflowStore;
import com.bs.approval.shared.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("mysql")
@RequestMapping("/api/v1/applications/travel/{id}")
public class SubmissionController {
    private final SubmissionService service;

    public SubmissionController(SubmissionService service) { this.service = service; }

    @PostMapping("/submit")
    public ApiResponse<WorkflowStore.Submitted> submit(Authentication actor, @PathVariable String id,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody SubmitRequest request) {
        return ok(service.submit((String) actor.getDetails(), actor.getName(), id, request.expectedVersion(), key));
    }

    @GetMapping("/submission")
    public ApiResponse<WorkflowStore.Snapshot> snapshot(Authentication actor, @PathVariable String id) {
        return ok(service.snapshot((String) actor.getDetails(), actor.getName(), id));
    }

    private static <T> ApiResponse<T> ok(T value) { return ApiResponse.success(value, UUID.randomUUID().toString()); }
    public record SubmitRequest(@NotNull Long expectedVersion) {}
}
