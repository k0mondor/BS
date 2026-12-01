package com.bs.approval.presentation.business;

import com.bs.approval.application.business.BusinessService;
import com.bs.approval.domain.business.BusinessStore.Type;
import com.bs.approval.domain.business.PurchaseDraft;
import com.bs.approval.domain.travel.WorkflowStore;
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
@RequestMapping("/api/v1/applications/purchase")
public class PurchaseController {
    private final BusinessService service;
    public PurchaseController(BusinessService service) { this.service=service; }
    @PostMapping public ResponseEntity<?> create(Authentication actor,@RequestBody PurchaseDraft draft) {
        return ResponseEntity.status(201).body(ok(service.create(session(actor),actor.getName(),Type.PURCHASE,draft)));
    }
    @PutMapping("/{id}") public ApiResponse<BusinessService.View> update(Authentication actor,@PathVariable String id,@Valid @RequestBody Update request) {
        return ok(service.update(session(actor),actor.getName(),Type.PURCHASE,id,request.expectedVersion(),request.draft()));
    }
    @DeleteMapping("/{id}") public ResponseEntity<Void> delete(Authentication actor,@PathVariable String id,@RequestParam long expectedVersion) {
        service.delete(session(actor),actor.getName(),Type.PURCHASE,id,expectedVersion); return ResponseEntity.noContent().build();
    }
    @GetMapping public ApiResponse<BusinessService.Page> list(Authentication actor,@RequestParam(required=false) String status,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size) {
        return ok(service.list(session(actor),actor.getName(),Type.PURCHASE,status,page,size));
    }
    @GetMapping("/{id}") public ApiResponse<BusinessService.View> detail(Authentication actor,@PathVariable String id) {
        return ok(service.detail(session(actor),actor.getName(),Type.PURCHASE,id));
    }
    @PostMapping("/{id}/submit") public ApiResponse<WorkflowStore.Submitted> submit(Authentication actor,@PathVariable String id,
            @RequestHeader("Idempotency-Key") String key,@Valid @RequestBody Submit request) {
        return ok(service.submit(session(actor),actor.getName(),Type.PURCHASE,id,request.expectedVersion(),key));
    }
    @GetMapping("/{id}/submission") public ApiResponse<WorkflowStore.Snapshot> snapshot(Authentication actor,@PathVariable String id) {
        return ok(service.snapshot(session(actor),actor.getName(),Type.PURCHASE,id));
    }
    private static String session(Authentication actor) { return (String)actor.getDetails(); }
    private static <T> ApiResponse<T> ok(T data) { return ApiResponse.success(data,UUID.randomUUID().toString()); }
    public record Update(@NotNull Long expectedVersion,@NotNull PurchaseDraft draft) {}
    public record Submit(@NotNull Long expectedVersion) {}
}
