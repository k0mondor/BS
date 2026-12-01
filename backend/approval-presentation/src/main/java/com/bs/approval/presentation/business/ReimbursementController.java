package com.bs.approval.presentation.business;

import com.bs.approval.application.business.BusinessService;
import com.bs.approval.domain.business.BusinessStore.Type;
import com.bs.approval.domain.business.ReimbursementDraft;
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
@RequestMapping("/api/v1/applications/reimbursement")
public class ReimbursementController {
    private final BusinessService service;
    public ReimbursementController(BusinessService service) { this.service=service; }
    @PostMapping public ResponseEntity<?> create(Authentication actor,@RequestBody ReimbursementDraft draft) {
        return ResponseEntity.status(201).body(ok(service.create(session(actor),actor.getName(),Type.REIMBURSEMENT,draft)));
    }
    @PutMapping("/{id}") public ApiResponse<BusinessService.View> update(Authentication actor,@PathVariable String id,@Valid @RequestBody Update request) {
        return ok(service.update(session(actor),actor.getName(),Type.REIMBURSEMENT,id,request.expectedVersion(),request.draft()));
    }
    @DeleteMapping("/{id}") public ResponseEntity<Void> delete(Authentication actor,@PathVariable String id,@RequestParam long expectedVersion) {
        service.delete(session(actor),actor.getName(),Type.REIMBURSEMENT,id,expectedVersion); return ResponseEntity.noContent().build();
    }
    @GetMapping public ApiResponse<BusinessService.Page> list(Authentication actor,@RequestParam(required=false) String status,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size) {
        return ok(service.list(session(actor),actor.getName(),Type.REIMBURSEMENT,status,page,size));
    }
    @GetMapping("/{id}") public ApiResponse<BusinessService.View> detail(Authentication actor,@PathVariable String id) {
        return ok(service.detail(session(actor),actor.getName(),Type.REIMBURSEMENT,id));
    }
    @PostMapping("/{id}/submit") public ApiResponse<WorkflowStore.Submitted> submit(Authentication actor,@PathVariable String id,
            @RequestHeader("Idempotency-Key") String key,@Valid @RequestBody Submit request) {
        return ok(service.submit(session(actor),actor.getName(),Type.REIMBURSEMENT,id,request.expectedVersion(),key));
    }
    @GetMapping("/{id}/submission") public ApiResponse<WorkflowStore.Snapshot> snapshot(Authentication actor,@PathVariable String id) {
        return ok(service.snapshot(session(actor),actor.getName(),Type.REIMBURSEMENT,id));
    }
    private static String session(Authentication actor) { return (String)actor.getDetails(); }
    private static <T> ApiResponse<T> ok(T data) { return ApiResponse.success(data,UUID.randomUUID().toString()); }
    public record Update(@NotNull Long expectedVersion,@NotNull ReimbursementDraft draft) {}
    public record Submit(@NotNull Long expectedVersion) {}
}
