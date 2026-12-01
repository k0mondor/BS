package com.bs.approval.domain.outbox;

import java.time.Instant;
import java.util.Optional;

/** 每次领取产生新令牌；所有完成操作都必须比较令牌和数据库租约时间。 */
public interface OutboxStore {
    record Delivery(String id, String applicationId, String type, String payload, Instant createdAt,
                    String token, int attempt) {}
    record Backlog(long pending, long processing, long dead, long oldestPendingSeconds) {}

    Optional<Delivery> claim(int leaseSeconds, int maxAttempts);
    boolean acknowledge(Delivery delivery);
    boolean fail(Delivery delivery, boolean terminal, int delaySeconds, String errorCode);
    Backlog backlog();
}
