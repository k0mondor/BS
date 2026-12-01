package com.bs.approval.presentation.travel;

import com.bs.approval.application.travel.FixedPolicyService;
import com.bs.approval.domain.travel.FixedPolicyStore;
import com.bs.approval.shared.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("mysql")
public class FixedPolicyController {
    private final FixedPolicyService service;
    public FixedPolicyController(FixedPolicyService service) { this.service=service; }
    @GetMapping("/api/v1/admin/fixed-approval-policy") public ApiResponse<?> current(Authentication actor) {
        return ok(service.current((String)actor.getDetails(),actor.getName()));
    }
    @PostMapping("/api/v1/admin/fixed-approval-policy") public ApiResponse<?> publish(Authentication actor,@Valid @RequestBody Publish request) {
        return ok(service.publish((String)actor.getDetails(),actor.getName(),request.expectedVersion(),request.groups(),request.reason()));
    }
    @GetMapping("/api/v1/tasks/{id}/votes") public ApiResponse<?> votes(Authentication actor,@PathVariable String id) {
        return ok(service.votes((String)actor.getDetails(),actor.getName(),id));
    }
    private static <T> ApiResponse<T> ok(T data) { return ApiResponse.success(data,UUID.randomUUID().toString()); }
    public record Publish(@NotNull Long expectedVersion,List<FixedPolicyStore.Group> groups,String reason) {}
}
