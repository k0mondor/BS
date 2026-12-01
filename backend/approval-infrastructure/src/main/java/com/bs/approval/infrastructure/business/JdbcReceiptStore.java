package com.bs.approval.infrastructure.business;

import com.bs.approval.domain.business.ReceiptStore;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("mysql")
public class JdbcReceiptStore implements ReceiptStore {
    private final JdbcTemplate jdbc;
    public JdbcReceiptStore(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    @Override public void lock(List<Identity> identities) {
        // 所有请求按同一顺序加指纹锁，串行化相同材料的竞争提交，避免双方都查不到对方。
        for(var identity:identities.stream().sorted().toList()) {
            jdbc.update("INSERT INTO receipt_identity(kind,fingerprint) VALUES (?,?) ON DUPLICATE KEY UPDATE kind=kind",identity.kind(),identity.fingerprint());
            jdbc.queryForList("SELECT kind FROM receipt_identity WHERE kind=? AND fingerprint=? FOR UPDATE",String.class,identity.kind(),identity.fingerprint());
        }
    }
    @Override public void record(String id,long owner,List<Identity> identities) {
        for(var identity:identities) {
            // 锁定读绕过 RR 较早的快照，读到前一竞争提交刚刚提交的事实。
            var matches=jdbc.queryForList("""
                    SELECT f.application_id FROM receipt_fingerprint f JOIN approval_application a ON a.id=f.application_id
                    WHERE f.kind=? AND f.fingerprint=? AND f.application_id<>? AND a.status IN ('IN_REVIEW','APPROVED')
                    ORDER BY f.application_id LIMIT 50 FOR SHARE
                    """,String.class,identity.kind(),identity.fingerprint(),id);
            for(String matched:matches) jdbc.update("""
                    INSERT INTO receipt_warning(application_id,kind,matched_application_id) VALUES (?,?,?)
                    ON DUPLICATE KEY UPDATE kind=kind
                    """,id,identity.kind(),matched);
            jdbc.update("INSERT INTO receipt_fingerprint(application_id,owner_id,kind,fingerprint) VALUES (?,?,?,?)",id,owner,identity.kind(),identity.fingerprint());
        }
    }
    @Override public List<Hit> hits(String id) {
        return jdbc.query("SELECT kind,matched_application_id FROM receipt_warning WHERE application_id=? ORDER BY kind,matched_application_id LIMIT 101",
                (rs,row)->new Hit(rs.getString(1),rs.getString(2)),id);
    }
    @Override public long count(String id) { return jdbc.queryForObject("SELECT COUNT(*) FROM receipt_warning WHERE application_id=?",Long.class,id); }
}
