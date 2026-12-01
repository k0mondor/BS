package com.bs.approval.presentation.query;

import com.bs.approval.application.query.QueryService;
import com.bs.approval.domain.query.ApplicationQuery.*;
import com.bs.approval.shared.ApiResponse;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("mysql")
public class QueryController {
    private final QueryService service;
    public QueryController(QueryService service) { this.service=service; }
    @GetMapping("/api/v1/applications")
    public ApiResponse<QueryService.Page> applications(Authentication actor,
            @RequestParam(required=false) String type,@RequestParam(required=false) String status,
            @RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate to,
            @RequestParam(required=false) String keyword,@RequestParam(defaultValue="SUBMITTED") DateBy dateBy,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size) {
        return ok(service.applications((String)actor.getDetails(),actor.getName(),new Filter(type,status,from,to,keyword,dateBy),page,size));
    }
    @GetMapping("/api/v1/statistics")
    public ApiResponse<QueryService.Statistics> statistics(Authentication actor,
            @RequestParam(defaultValue="PERSONAL") Scope scope,@RequestParam(required=false) String type,
            @RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate to) {
        return ok(service.statistics((String)actor.getDetails(),actor.getName(),scope,type,from,to));
    }
    private static <T> ApiResponse<T> ok(T value) { return ApiResponse.success(value,UUID.randomUUID().toString()); }
}
