package com.bs.approval.presentation.business;

import com.bs.approval.application.business.CopyService;
import com.bs.approval.shared.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("mysql")
public class CopyController {
    private final CopyService service;
    public CopyController(CopyService service) { this.service = service; }
    @PostMapping("/api/v1/applications/{id}/copy")
    public ResponseEntity<?> copy(Authentication actor, @PathVariable String id,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody Request request) {
        return ResponseEntity.status(201).body(ApiResponse.success(service.copy((String) actor.getDetails(),
                actor.getName(), id, request.expectedVersion(), key), UUID.randomUUID().toString()));
    }
    public record Request(@NotNull Long expectedVersion) {}
}
