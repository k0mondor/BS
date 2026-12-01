package com.bs.approval.infrastructure.business;

import com.bs.approval.domain.business.CopyStore;
import com.bs.approval.domain.travel.TravelFailure;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("mysql")
public class JdbcCopyStore implements CopyStore {
    private final JdbcTemplate jdbc;
    public JdbcCopyStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public Optional<Result> claim(long owner, String key, String digest, String originalId) {
        byte[] bytes = key.getBytes(StandardCharsets.US_ASCII);
        jdbc.update("""
                INSERT INTO application_copy_request(owner_id,idempotency_key,payload_hash,original_id)
                VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE idempotency_key=idempotency_key
                """, owner, bytes, digest, originalId);
        return jdbc.query("""
                SELECT * FROM application_copy_request WHERE owner_id=? AND idempotency_key=? FOR UPDATE
                """, (rs, row) -> {
                    if (!digest.equals(rs.getString("payload_hash"))) {
                        throw new TravelFailure(TravelFailure.Kind.CONFLICT, "同一幂等键不能用于不同复制请求");
                    }
                    String id = rs.getString("new_application_id");
                    return id == null ? Optional.<Result>empty() : Optional.of(new Result(
                            rs.getString("original_id"), id, rs.getString("application_type"),
                            rs.getString("application_number"), 0, "DRAFT"));
                }, owner, bytes).getFirst();
    }

    @Override public void complete(long owner, String key, Result result) {
        if (jdbc.update("""
                UPDATE application_copy_request SET new_application_id=?,application_type=?,application_number=?
                WHERE owner_id=? AND idempotency_key=? AND new_application_id IS NULL
                """, result.applicationId(), result.applicationType(), result.number(), owner,
                key.getBytes(StandardCharsets.US_ASCII)) != 1) throw new IllegalStateException("复制结果保存失败");
    }

    @Override public void link(String id, String originalId) {
        if (jdbc.update("UPDATE approval_application SET original_application_id=? WHERE id=? AND status='DRAFT' AND version=0",
                originalId, id) != 1) throw new IllegalStateException("原申请关联失败");
    }
}
