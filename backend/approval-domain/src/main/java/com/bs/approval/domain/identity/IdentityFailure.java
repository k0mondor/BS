package com.bs.approval.domain.identity;

/** 业务失败码与 HTTP 解耦，由接口层决定状态码。 */
public class IdentityFailure extends RuntimeException {
    public enum Kind { INVALID, CONFLICT, FORBIDDEN, NOT_FOUND }
    private final Kind kind;

    public IdentityFailure(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() { return kind; }
}
