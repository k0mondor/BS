package com.bs.approval.domain.identity;
import java.time.Instant;
import java.util.Optional;
/** 所有时间使用 UTC；刷新凭据仅存摘要。 */
public interface SessionStore {
    void create(String id, long userId, long version, String refreshHash, Instant expiresAt);
    Optional<UserAccount> current(String sessionId, String username, boolean lock);
    Optional<SessionOwner> lockByRefreshHash(String hash);
    boolean rotate(String id, String oldHash, String newHash);
    void revoke(String id);
    record SessionOwner(String id, UserAccount user, Instant expiresAt) {}
}
