package com.bs.approval.presentation.business;

import com.bs.approval.application.business.ReceiptOcrService;
import com.bs.approval.shared.ApiResponse;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController @Profile("mysql")
public class ReceiptOcrController {
    private final ReceiptOcrService service;
    public ReceiptOcrController(ReceiptOcrService service) { this.service=service; }
    public record Start(String attachmentId,long expectedVersion) {}
    @PostMapping("/api/v1/applications/reimbursement/{id}/ocr")
    public ApiResponse<?> start(Authentication actor,@PathVariable String id,@RequestBody Start body,@RequestHeader("Idempotency-Key") String key) {
        return response(service.start((String)actor.getDetails(),actor.getName(),id,body.attachmentId(),body.expectedVersion(),key));
    }
    @GetMapping("/api/v1/receipt-ocr/{id}") public ApiResponse<?> get(Authentication actor,@PathVariable String id) {
        return response(service.get((String)actor.getDetails(),actor.getName(),id));
    }
    @PostMapping("/api/v1/receipt-ocr/{id}/confirm") public ApiResponse<?> confirm(Authentication actor,@PathVariable String id,
            @RequestBody ReceiptOcrService.Confirmation body,@RequestHeader("Idempotency-Key") String key) {
        return response(service.confirm((String)actor.getDetails(),actor.getName(),id,body,key));
    }
    private static ApiResponse<?> response(Object value) { return ApiResponse.success(value,UUID.randomUUID().toString()); }
}
