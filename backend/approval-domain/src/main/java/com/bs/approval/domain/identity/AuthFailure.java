package com.bs.approval.domain.identity;
public class AuthFailure extends RuntimeException {
    public AuthFailure() { super("账号凭据无效或会话已失效"); }
}
