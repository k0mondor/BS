package com.bs.approval.application.identity;

import com.bs.approval.domain.identity.*;
import java.util.List;
import java.util.Locale;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 注册与部门确认是两条独立用例，注册者不能自行激活账号或指定角色。 */
@Service
@Profile("mysql")
public class RegistrationService {
    private final RegistrationStore registrations;
    private final PasswordHasher passwords;
    private final SessionStore sessions;

    public RegistrationService(RegistrationStore registrations, PasswordHasher passwords, SessionStore sessions) {
        this.registrations = registrations;
        this.passwords = passwords;
        this.sessions = sessions;
    }

    @Transactional
    public String register(String username, String email, String displayName, String password, long departmentId) {
        if (username == null || email == null || displayName == null) {
            throw new IdentityFailure(IdentityFailure.Kind.INVALID, "注册信息不完整");
        }
        String normalizedUsername = username.strip().toLowerCase(Locale.ROOT);
        String normalizedEmail = email.strip().toLowerCase(Locale.ROOT);
        String name = displayName.strip();
        if (!normalizedUsername.matches("[a-z0-9][a-z0-9._-]{2,63}") || name.isEmpty() || name.length() > 100
                || normalizedEmail.length() > 254 || !normalizedEmail.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
                || departmentId <= 0) {
            throw new IdentityFailure(IdentityFailure.Kind.INVALID, "注册信息不符合要求");
        }
        String hash = passwords.hash(password);
        return Long.toString(registrations.createPending(normalizedUsername, normalizedEmail, name, hash, departmentId));
    }

    @Transactional
    public void confirm(String sessionId, String actorName, long userId, long departmentId, String reason) {
        var actor = requireAdministrator(sessionId, actorName);
        if (userId <= 0 || departmentId <= 0 || reason == null || reason.isBlank() || reason.length() > 500) {
            throw new IdentityFailure(IdentityFailure.Kind.INVALID, "部门确认参数不符合要求");
        }
        registrations.confirmDepartment(actor.id(), userId, departmentId, reason.strip());
    }

    @Transactional
    public List<RegistrationStore.PendingUser> pending(String sessionId, String actorName, int page, int size) {
        requireAdministrator(sessionId, actorName);
        if (page < 1 || page > 100000 || size < 1 || size > 100) {
            throw new IdentityFailure(IdentityFailure.Kind.INVALID, "分页参数不符合要求");
        }
        return registrations.pendingUsers((page - 1) * size, size);
    }

    public List<RegistrationStore.Department> departments() { return registrations.activeDepartments(); }

    private UserAccount requireAdministrator(String sessionId, String actorName) {
        // 在操作事务内再次验证会话，并持有共享锁，避免只依赖请求入口的权限快照。
        var actor = sessions.current(sessionId, actorName, true).orElseThrow(AuthFailure::new);
        if (actor.status() != AccountStatus.ACTIVE || !actor.roleCodes().contains("SYSTEM_ADMIN")) {
            throw new IdentityFailure(IdentityFailure.Kind.FORBIDDEN, "需要有效的系统管理员权限");
        }
        return actor;
    }
}
