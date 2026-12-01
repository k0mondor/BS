package com.bs.approval.infrastructure.identity;

import com.bs.approval.domain.identity.*;
import java.sql.Statement;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** 由应用层事务包围：用户、普通员工角色与审计不能部分成功。 */
@Repository
@Profile("mysql")
public class JdbcRegistrationStore implements RegistrationStore {
    private final JdbcTemplate jdbc;

    public JdbcRegistrationStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public long createPending(String username, String email, String displayName, String hash, long departmentId) {
        requireActiveDepartment(departmentId);
        var roles = jdbc.queryForList("SELECT id FROM `role` WHERE role_code='EMPLOYEE' AND status='ACTIVE' FOR SHARE", Long.class);
        if (roles.isEmpty()) throw new IdentityFailure(IdentityFailure.Kind.CONFLICT, "普通员工角色不可用");
        var key = new GeneratedKeyHolder();
        try {
            jdbc.update(connection -> {
                var statement = connection.prepareStatement("""
                    INSERT INTO user_account(username,email_normalized,display_name,password_hash,requested_department_id,status)
                    VALUES (?,?,?,?,?,'PENDING_DEPARTMENT')
                    """, Statement.RETURN_GENERATED_KEYS);
                statement.setString(1, username);
                statement.setString(2, email);
                statement.setString(3, displayName);
                statement.setString(4, hash);
                statement.setLong(5, departmentId);
                return statement;
            }, key);
        } catch (DuplicateKeyException duplicate) {
            throw new IdentityFailure(IdentityFailure.Kind.CONFLICT, "用户名或邮箱已被使用");
        }
        long id = java.util.Objects.requireNonNull(key.getKey()).longValue();
        jdbc.update("INSERT INTO user_role(user_id,role_id) VALUES (?,?)", id, roles.getFirst());
        return id;
    }

    @Override
    public void confirmDepartment(long actorId, long userId, long departmentId, String reason) {
        requireActiveDepartment(departmentId);
        var users = jdbc.query("""
            SELECT requested_department_id,status FROM user_account WHERE id=? FOR UPDATE
            """, (rs, row) -> new PendingState(rs.getObject(1, Long.class), rs.getString(2)), userId);
        if (users.isEmpty()) throw new IdentityFailure(IdentityFailure.Kind.NOT_FOUND, "用户不存在");
        var before = users.getFirst();
        if (!"PENDING_DEPARTMENT".equals(before.status())) {
            throw new IdentityFailure(IdentityFailure.Kind.CONFLICT, "用户已被处理或已停用");
        }
        jdbc.update("""
            UPDATE user_account SET department_id=?,status='ACTIVE',auth_version=auth_version+1 WHERE id=?
            """, departmentId, userId);
        jdbc.update("""
            INSERT INTO department_confirmation_audit
            (actor_id,user_id,requested_department_id,confirmed_department_id,before_status,after_status,reason)
            VALUES (?,?,?,?,'PENDING_DEPARTMENT','ACTIVE',?)
            """, actorId, userId, before.requestedDepartment(), departmentId, reason);
    }

    @Override
    public List<Department> activeDepartments() {
        return jdbc.query("SELECT id,name FROM department WHERE status='ACTIVE' ORDER BY id",
                (rs,row) -> new Department(rs.getString(1), rs.getString(2)));
    }

    @Override
    public List<PendingUser> pendingUsers(int offset, int limit) {
        return jdbc.query("""
            SELECT id,username,display_name,requested_department_id FROM user_account
            WHERE status='PENDING_DEPARTMENT' ORDER BY id LIMIT ? OFFSET ?
            """, (rs,row) -> new PendingUser(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4)), limit,offset);
    }

    private void requireActiveDepartment(long id) {
        var rows = jdbc.queryForList("SELECT id FROM department WHERE id=? AND status='ACTIVE' FOR SHARE", Long.class, id);
        if (rows.isEmpty()) throw new IdentityFailure(IdentityFailure.Kind.INVALID, "部门不存在或已停用");
    }

    private record PendingState(Long requestedDepartment, String status) {}
}
