package com.bs.approval.infrastructure.outbox;

import com.bs.approval.domain.outbox.OutboxStore;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Profile("mysql")
public class JdbcOutboxStore implements OutboxStore {
    private final JdbcTemplate jdbc;
    public JdbcOutboxStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    // READ COMMITTED 减少队列表的间隙锁；SKIP LOCKED 仅用于领取，不用于普通业务查询。
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED, timeout = 5)
    public Optional<Delivery> claim(int leaseSeconds, int maxAttempts) {
        if (leaseSeconds < 1 || maxAttempts < 1) throw new IllegalArgumentException("Invalid lease or attempts");
        // 两次等值索引扫描，避免 status IN + 全局排序先锁住许多候选行。
        // 先恢复过期租约，防止持续的新事件使崩溃事件长期得不到处理。
        var candidates = due("PROCESSING");
        if (candidates.isEmpty()) candidates = due("PENDING");
        if (candidates.isEmpty()) return Optional.empty();
        var delivery = candidates.getFirst();
        // 崩溃也消耗尝试次数，否则一个总在崩溃的事件会无限占据队列。
        if (delivery.attempt() > maxAttempts) {
            jdbc.update("""
                    UPDATE business_outbox SET status='DEAD',lease_token=NULL,lease_until=NULL,
                    last_error='ATTEMPTS_EXHAUSTED' WHERE id=?
                    """, delivery.id());
            return Optional.empty();
        }
        jdbc.update("""
                UPDATE business_outbox SET status='PROCESSING',attempts=attempts+1,lease_token=?,
                lease_until=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)),
                available_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)) WHERE id=?
                """, delivery.token(), leaseSeconds, leaseSeconds, delivery.id());
        return Optional.of(delivery);
    }

    private java.util.List<Delivery> due(String status) {
        return jdbc.query("""
                SELECT id,application_id,event_type,payload_json,created_at,attempts
                FROM business_outbox FORCE INDEX (idx_outbox_poll)
                WHERE status=? AND available_at<=UTC_TIMESTAMP(6)
                ORDER BY available_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (rs, row) -> new Delivery(rs.getString("id"), rs.getString("application_id"),
                rs.getString("event_type"), rs.getString("payload_json"),
                rs.getTimestamp("created_at").toInstant(), UUID.randomUUID().toString(), rs.getInt("attempts") + 1), status);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public boolean acknowledge(Delivery delivery) {
        return jdbc.update("""
                UPDATE business_outbox SET status='DELIVERED',delivered_at=UTC_TIMESTAMP(6),
                lease_token=NULL,lease_until=NULL,last_error=NULL
                WHERE id=? AND status='PROCESSING' AND lease_token=? AND lease_until>UTC_TIMESTAMP(6)
                """, delivery.id(), delivery.token()) == 1;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public boolean fail(Delivery delivery, boolean terminal, int delaySeconds, String errorCode) {
        if (delaySeconds < 0 || errorCode == null || !errorCode.matches("[A-Z0-9_]{1,64}")) {
            throw new IllegalArgumentException("Invalid retry delay or error code");
        }
        return jdbc.update("""
                UPDATE business_outbox SET status=?,available_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)),
                lease_token=NULL,lease_until=NULL,last_error=?
                WHERE id=? AND status='PROCESSING' AND lease_token=? AND lease_until>UTC_TIMESTAMP(6)
                """, terminal ? "DEAD" : "PENDING", delaySeconds, errorCode, delivery.id(), delivery.token()) == 1;
    }

    @Override
    @Transactional(readOnly = true, timeout = 5)
    public Backlog backlog() {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(status='PENDING'),0) pending,
                COALESCE(SUM(status='PROCESSING'),0) processing, COALESCE(SUM(status='DEAD'),0) dead,
                COALESCE(MAX(CASE WHEN status IN ('PENDING','PROCESSING')
                    THEN GREATEST(0,TIMESTAMPDIFF(SECOND,created_at,UTC_TIMESTAMP(6))) END),0) age
                FROM business_outbox WHERE status IN ('PENDING','PROCESSING','DEAD')
                """, (rs, row) -> new Backlog(rs.getLong("pending"), rs.getLong("processing"),
                rs.getLong("dead"), rs.getLong("age")));
    }
}
