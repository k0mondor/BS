package com.bs.approval.infrastructure.identity;

import com.bs.approval.domain.identity.PasswordHasher;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 只在显式本地模式下提供；整个初始化要么成功，要么回滚。 */
@Component
@Profile("mysql & local & !prod & !production")
public class LocalDemoDataInitializer {
    private final JdbcTemplate jdbc;
    private final PasswordHasher passwords;

    public LocalDemoDataInitializer(JdbcTemplate jdbc, PasswordHasher passwords) {
        this.jdbc = jdbc;
        this.passwords = passwords;
    }

    @Transactional
    public Result initialize(String rawPassword) {
        // 先验证密码，错误配置不能造成部分数据写入。
        String firstHash = passwords.hash(rawPassword);
        // 以基础部门行为锁，串行化同一数据库上的并发初始化。
        department("RD", true);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_account", Long.class) != 0L) {
            return Result.SKIPPED_EXISTING_USERS;
        }
        long rd = department("RD", false);
        long finance = department("FINANCE", false);
        create("demo.employee", "演示员工", rd, firstHash);
        create("demo.manager", "演示部门负责人", rd, passwords.hash(rawPassword), "DEPARTMENT_MANAGER");
        create("demo.finance", "演示财务审批人", finance, passwords.hash(rawPassword), "FINANCE_APPROVER");
        create("demo.leader", "演示企业负责人", rd, passwords.hash(rawPassword), "COMPANY_LEADER");
        create("demo.admin", "演示管理员", rd, passwords.hash(rawPassword), "SYSTEM_ADMIN");
        jdbc.update("UPDATE department SET manager_user_id = (SELECT id FROM user_account WHERE username = ?) WHERE id = ?",
                "demo.manager", rd);
        // 仅空库显式演示初始化时绑定初始岗位；后续配置发布使用新版本。
        jdbc.update("""
                UPDATE travel_rule_version SET
                finance_user_id=(SELECT id FROM user_account WHERE username='demo.finance'),
                leader_user_id=(SELECT id FROM user_account WHERE username='demo.leader')
                WHERE id=1 AND finance_user_id IS NULL AND leader_user_id IS NULL
                """);
        return Result.CREATED;
    }

    private long department(String code, boolean lock) {
        return jdbc.queryForObject("SELECT id FROM department WHERE code = ? AND status = 'ACTIVE'"
                + (lock ? " FOR UPDATE" : ""), Long.class, code);
    }

    private void create(String username, String name, long departmentId, String hash, String... additionalRoles) {
        jdbc.update("""
                INSERT INTO user_account
                    (username, email_normalized, display_name, password_hash,
                     requested_department_id, department_id, status)
                VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE')
                """, username, username + "@example.invalid", name, hash, departmentId, departmentId);
        long userId = jdbc.queryForObject("SELECT id FROM user_account WHERE username = ?", Long.class, username);
        assign(userId, "EMPLOYEE");
        for (String role : additionalRoles) {
            assign(userId, role);
        }
    }

    private void assign(long userId, String code) {
        long roleId = jdbc.queryForObject("SELECT id FROM `role` WHERE role_code = ? AND status = 'ACTIVE'",
                Long.class, code);
        jdbc.update("INSERT INTO user_role (user_id, role_id) VALUES (?, ?)", userId, roleId);
    }

    public enum Result { CREATED, SKIPPED_EXISTING_USERS }
}
