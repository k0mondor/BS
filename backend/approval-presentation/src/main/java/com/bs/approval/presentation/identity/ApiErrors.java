package com.bs.approval.presentation.identity;
import com.bs.approval.domain.identity.AuthFailure;
import com.bs.approval.shared.ApiResponse;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(com.bs.approval.domain.travel.StorageFailure.class)
    public ResponseEntity<?> storageFailure() { return error(503, "STORAGE_UNAVAILABLE", "附件存储暂不可用"); }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<?> uploadTooLarge() { return error(413, "UPLOAD_TOO_LARGE", "附件超过上传限额"); }
    @ExceptionHandler(com.bs.approval.domain.travel.TravelFailure.class)
    public ResponseEntity<?> travelFailure(com.bs.approval.domain.travel.TravelFailure failure) {
        int status = switch (failure.kind()) {
            case INVALID -> 400;
            case FORBIDDEN -> 403;
            case NOT_FOUND -> 404;
            case CONFLICT -> 409;
        };
        return error(status, failure.kind().name(), failure.getMessage());
    }
    @ExceptionHandler(com.bs.approval.domain.identity.IdentityFailure.class)
    public ResponseEntity<?> identityFailure(com.bs.approval.domain.identity.IdentityFailure failure) {
        int status = switch (failure.kind()) {
            case INVALID -> 400;
            case CONFLICT -> 409;
            case FORBIDDEN -> 403;
            case NOT_FOUND -> 404;
        };
        return error(status, failure.kind().name(), failure.getMessage());
    }
    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    public ResponseEntity<?> dependencyFailure() { return error(503,"DEPENDENCY_UNAVAILABLE","数据库暂不可用，请稍后重试"); }
    @ExceptionHandler(AuthFailure.class)
    public ResponseEntity<?> unauthorized() { return error(401,"UNAUTHORIZED","账号凭据无效或会话已失效"); }
    @ExceptionHandler({MethodArgumentNotValidException.class,IllegalArgumentException.class,
            org.springframework.http.converter.HttpMessageNotReadableException.class})
    public ResponseEntity<?> badRequest() { return error(400,"INVALID_REQUEST","请求字段不符合要求"); }
    public static ResponseEntity<?> error(int status,String code,String message) {
        return ResponseEntity.status(status).body(new ApiResponse<>(code,message,null,UUID.randomUUID().toString()));
    }
}
