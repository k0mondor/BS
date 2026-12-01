package com.bs.approval.infrastructure.identity;
import com.bs.approval.domain.identity.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("mysql")
public class JdbcSessionStore implements SessionStore {
    private final JdbcTemplate jdbc;
    private final UserAccountRepository users;
    public JdbcSessionStore(JdbcTemplate jdbc, UserAccountRepository users) { this.jdbc = jdbc; this.users = users; }

    public void create(String id, long userId, long version, String hash, Instant expires) {
        jdbc.update("INSERT INTO login_session(session_id,user_id,auth_version,refresh_token_hash,expires_at) VALUES (?,?,?,?,?)",
                id,userId,version,hash,Timestamp.from(expires));
    }

    public Optional<UserAccount> current(String id, String username, boolean lock) {
        var rows = jdbc.queryForList("""
            SELECT u.username FROM login_session s JOIN user_account u ON u.id=s.user_id
            WHERE s.session_id=? AND u.username=? AND s.revoked_at IS NULL
            AND s.expires_at>CURRENT_TIMESTAMP(6) AND s.auth_version=u.auth_version AND u.status<>'DISABLED'
            """ + (lock ? " FOR SHARE" : ""), String.class,id,username);
        if (rows.isEmpty()) return Optional.empty();
        if (lock) {
            // 管理写入期间固定当前角色关系；后续撤权更新须在同一事务增加 auth_version。
            jdbc.queryForList("""
                SELECT ur.role_id FROM user_role ur JOIN user_account u ON u.id=ur.user_id
                JOIN `role` r ON r.id=ur.role_id WHERE u.username=? FOR SHARE
                """, Long.class, username);
        }
        return users.findByUsername(rows.getFirst());
    }

    public Optional<SessionOwner> lockByRefreshHash(String hash) {
        var rows = jdbc.query("""
            SELECT s.session_id,u.username,s.expires_at FROM login_session s
            JOIN user_account u ON u.id=s.user_id
            WHERE s.refresh_token_hash=? AND s.revoked_at IS NULL AND s.expires_at>CURRENT_TIMESTAMP(6)
            AND s.auth_version=u.auth_version AND u.status<>'DISABLED' FOR UPDATE
            """, (rs,n) -> new String[]{rs.getString(1),rs.getString(2),rs.getTimestamp(3).toInstant().toString()}, hash);
        if (rows.isEmpty()) return Optional.empty();
        var row = rows.getFirst();
        return users.findByUsername(row[1]).map(u -> new SessionOwner(row[0],u,Instant.parse(row[2])));
    }

    public boolean rotate(String id,String oldHash,String newHash) {
        return jdbc.update("UPDATE login_session SET refresh_token_hash=? WHERE session_id=? AND refresh_token_hash=? AND revoked_at IS NULL",
                newHash,id,oldHash)==1;
    }
    public void revoke(String id) {
        jdbc.update("UPDATE login_session SET revoked_at=CURRENT_TIMESTAMP(6) WHERE session_id=? AND revoked_at IS NULL", id);
    }
}
