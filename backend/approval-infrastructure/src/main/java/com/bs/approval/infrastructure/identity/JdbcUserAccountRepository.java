package com.bs.approval.infrastructure.identity;

import com.bs.approval.domain.identity.AccountStatus;
import com.bs.approval.domain.identity.UserAccount;
import com.bs.approval.domain.identity.UserAccountRepository;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Profile("mysql")
public class JdbcUserAccountRepository implements UserAccountRepository {
    private final JdbcTemplate jdbc;

    public JdbcUserAccountRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Optional<UserAccount> findByUsername(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        String normalized = username.strip().toLowerCase(Locale.ROOT);
        var accounts = jdbc.query("""
                SELECT id, username, email_normalized, display_name, password_hash,
                       requested_department_id, department_id, status, auth_version
                FROM user_account WHERE username = ?
                """, (rs, row) -> new UserAccount(
                rs.getLong("id"), rs.getString("username"), rs.getString("email_normalized"),
                rs.getString("display_name"), rs.getString("password_hash"),
                rs.getObject("requested_department_id", Long.class),
                rs.getObject("department_id", Long.class),
                AccountStatus.valueOf(rs.getString("status")), rs.getLong("auth_version"), java.util.Set.of()),
                normalized);
        if (accounts.isEmpty()) {
            return Optional.empty();
        }
        var account = accounts.getFirst();
        var roles = jdbc.queryForList("""
                SELECT r.role_code FROM user_role ur
                JOIN `role` r ON r.id = ur.role_id
                WHERE ur.user_id = ? AND r.status = 'ACTIVE'
                """, String.class, account.id());
        return Optional.of(new UserAccount(account.id(), account.username(), account.emailNormalized(),
                account.displayName(), account.passwordHash(), account.requestedDepartmentId(),
                account.departmentId(), account.status(), account.authVersion(), new HashSet<>(roles)));
    }
}
