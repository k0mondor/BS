package com.bs.approval.presentation.business;

import com.bs.approval.application.business.ReceiptWarningService;
import com.bs.approval.shared.ApiResponse;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("mysql")
public class ReceiptWarningController {
    private final ReceiptWarningService service;
    public ReceiptWarningController(ReceiptWarningService service) { this.service=service; }
    @GetMapping("/api/v1/applications/reimbursement/{id}/receipt-warnings") public ApiResponse<?> warnings(Authentication actor,@PathVariable String id) {
        return ApiResponse.success(service.warnings((String)actor.getDetails(),actor.getName(),id),UUID.randomUUID().toString());
    }
}
