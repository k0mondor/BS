package com.bs.approval.presentation.identity;

import com.bs.approval.application.identity.RegistrationService;
import com.bs.approval.domain.identity.RegistrationStore;
import com.bs.approval.shared.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("mysql")
@RequestMapping("/api/v1")
public class RegistrationController {
    private final RegistrationService registrations;

    public RegistrationController(RegistrationService registrations) { this.registrations = registrations; }

    @GetMapping("/departments")
    public ApiResponse<List<RegistrationStore.Department>> departments() {
        return ok(registrations.departments());
    }

    @PostMapping("/auth/register")
    public ResponseEntity<ApiResponse<AccountResult>> register(@Valid @RequestBody RegisterRequest request) {
        String id = registrations.register(request.username(), request.email(), request.displayName(),
                request.password(), Long.parseLong(request.requestedDepartmentId()));
        return ResponseEntity.status(201).body(ok(new AccountResult(id, "PENDING_DEPARTMENT")));
    }

    @GetMapping("/admin/users/pending")
    public ApiResponse<PendingPage> pending(Authentication actor, @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="20") int size) {
        var items = registrations.pending((String) actor.getDetails(), actor.getName(), page, size);
        return ok(new PendingPage(items, page, size));
    }

    @PostMapping("/admin/users/{userId}/confirm-department")
    public ApiResponse<AccountResult> confirm(Authentication actor, @PathVariable String userId,
            @Valid @RequestBody ConfirmRequest request) {
        registrations.confirm((String) actor.getDetails(), actor.getName(), Long.parseLong(userId),
                Long.parseLong(request.departmentId()), request.reason());
        return ok(new AccountResult(userId, "ACTIVE"));
    }

    private <T> ApiResponse<T> ok(T data) { return ApiResponse.success(data, UUID.randomUUID().toString()); }

    public record AccountResult(String id, String status) {}

    public record PendingPage(List<RegistrationStore.PendingUser> items, int page, int size) {}

    public record RegisterRequest(
            @NotBlank @Size(max=64) String username,
            @NotBlank @Email @Size(max=254) String email,
            @NotBlank @Size(max=100) String displayName,
            @NotBlank @Size(max=72) String password,
            @NotBlank @Pattern(regexp="[1-9][0-9]{0,18}") String requestedDepartmentId) {
        @Override public String toString() { return "RegisterRequest[redacted]"; }
    }

    public record ConfirmRequest(
            @NotBlank @Pattern(regexp="[1-9][0-9]{0,18}") String departmentId,
            @NotBlank @Size(max=500) String reason) {}
}
