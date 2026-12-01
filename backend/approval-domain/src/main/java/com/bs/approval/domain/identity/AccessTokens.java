package com.bs.approval.domain.identity;
public interface AccessTokens {
    String issue(UserAccount user, String sessionId);
}
