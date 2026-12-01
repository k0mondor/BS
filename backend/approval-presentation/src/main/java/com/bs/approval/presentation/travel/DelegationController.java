package com.bs.approval.presentation.travel;

import com.bs.approval.application.travel.DelegationService;
import com.bs.approval.shared.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("mysql")
public class DelegationController {
    private final DelegationService service;
    public DelegationController(DelegationService service) { this.service=service; }
    @PostMapping("/api/v1/tasks/{id}/delegate") public ApiResponse<?> delegate(Authentication actor,@PathVariable String id,
            @RequestHeader("Idempotency-Key") String key,@Valid @RequestBody Request request) {
        return ok(service.delegate((String)actor.getDetails(),actor.getName(),id,request.expectedVersion(),request.expectedTaskVersion(),request.toUserId(),request.reason(),key));
    }
    @GetMapping("/api/v1/tasks/{id}/delegations") public ApiResponse<?> history(Authentication actor,@PathVariable String id) {
        return ok(service.history((String)actor.getDetails(),actor.getName(),id));
    }
    private static <T> ApiResponse<T> ok(T data) { return ApiResponse.success(data,UUID.randomUUID().toString()); }
    public record Request(@NotNull Long expectedVersion,@NotNull Long expectedTaskVersion,@NotNull Long toUserId,String reason) {}
}
