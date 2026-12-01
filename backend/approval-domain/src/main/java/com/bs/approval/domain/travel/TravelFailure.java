package com.bs.approval.domain.travel;

/** 用例失败，不向调用者暴露数据库细节。 */
public class TravelFailure extends RuntimeException {
    public enum Kind { INVALID, FORBIDDEN, NOT_FOUND, CONFLICT }

    private final Kind kind;

    public TravelFailure(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() { return kind; }
}
