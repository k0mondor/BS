package com.bs.approval.presentation.system;

import com.bs.approval.application.system.SystemStatusService;
import com.bs.approval.application.system.SystemStatusService.SystemStatus;
import com.bs.approval.shared.ApiResponse;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SystemStatusController {
    private final SystemStatusService service;

    public SystemStatusController(SystemStatusService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/system/status")
    public ApiResponse<SystemStatus> status() {
        return ApiResponse.success(service.getStatus(), UUID.randomUUID().toString());
    }
}
