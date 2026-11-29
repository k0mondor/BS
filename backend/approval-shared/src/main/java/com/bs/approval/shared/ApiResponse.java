package com.bs.approval.shared;

/** 所有业务接口共用的响应结构；requestId 用于关联日志。 */
public record ApiResponse<T>(String code, String message, T data, String requestId) {
    public static <T> ApiResponse<T> success(T data, String requestId) {
        return new ApiResponse<>("OK", "success", data, requestId);
    }
}
