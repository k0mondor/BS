package com.bs.approval.presentation.travel;

import com.bs.approval.application.travel.TravelService;
import com.bs.approval.domain.travel.TravelDraft;
import com.bs.approval.domain.travel.TravelStore;
import com.bs.approval.shared.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("mysql")
@RequestMapping("/api/v1/applications/travel")
public class TravelController {
    private final TravelService service;

    public TravelController(TravelService service) { this.service = service; }

    @PostMapping
    public ResponseEntity<ApiResponse<DetailResponse>> create(Authentication actor,
            @RequestBody TravelDraft draft) {
        var result = service.create(session(actor), actor.getName(), draft);
        return ResponseEntity.status(201).body(ok(DetailResponse.from(result)));
    }

    /** PUT 完整替换草稿字段；省略或 null 的字段会被清空。 */
    @PutMapping("/{id}")
    public ApiResponse<DetailResponse> update(Authentication actor, @PathVariable String id,
            @Valid @RequestBody UpdateRequest request) {
        return ok(DetailResponse.from(service.update(session(actor), actor.getName(), id,
                request.expectedVersion(), request.draft())));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(Authentication actor, @PathVariable String id,
            @RequestParam long expectedVersion) {
        service.delete(session(actor), actor.getName(), id, expectedVersion);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}")
    public ApiResponse<DetailResponse> detail(Authentication actor, @PathVariable String id) {
        return ok(DetailResponse.from(service.detail(session(actor), actor.getName(), id)));
    }

    @GetMapping
    public ApiResponse<TravelService.Page> list(Authentication actor,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(service.list(session(actor), actor.getName(), status, page, size));
    }

    private static String session(Authentication actor) { return (String) actor.getDetails(); }

    private static <T> ApiResponse<T> ok(T value) {
        return ApiResponse.success(value, UUID.randomUUID().toString());
    }

    public record UpdateRequest(@NotNull Long expectedVersion, @NotNull TravelDraft draft) {}

    public record DetailResponse(TravelStore.Detail application, Long durationDays) {
        static DetailResponse from(TravelStore.Detail detail) {
            return new DetailResponse(detail, detail.draft().durationDays());
        }
    }
}
