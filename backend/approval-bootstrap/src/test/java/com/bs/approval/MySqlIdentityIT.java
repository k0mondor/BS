package com.bs.approval;

import com.bs.approval.domain.identity.AccountStatus;
import com.bs.approval.domain.identity.PasswordHasher;
import com.bs.approval.domain.identity.UserAccountRepository;
import com.bs.approval.infrastructure.identity.LocalDemoDataInitializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "approval.demo.enabled=false")
@ActiveProfiles({"mysql", "local"})
@Testcontainers
class MySqlIdentityIT {
    // 独立容器，无宿主机数据卷，不使用用户的 bs_approval 数据库。
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse(
            System.getProperty("test.mysql.image", "mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
            .withDatabaseName("identity_test")
            .withUsername("identity_test")
            .withPassword("test-only-container-password");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired UserAccountRepository users;
    @Autowired PasswordHasher passwords;
    @Autowired LocalDemoDataInitializer initializer;
    @Autowired Flyway flyway;

    @BeforeEach
    void resetOnlyIsolatedTestDatabase() {
        jdbc.update("UPDATE department SET manager_user_id = NULL, status = 'ACTIVE'");
        jdbc.update("DELETE FROM user_role");
        jdbc.update("DELETE FROM user_account");
        jdbc.update("UPDATE `role` SET status = 'ACTIVE'");
    }

    @Test
    void migrationsSeedReferenceDataAndCanRunAgain() {
        assertEquals(3L, count("department"));
        assertEquals(5L, count("`role`"));
        assertEquals(0L, count("user_account"));
        assertTrue(flyway.validateWithResult().validationSuccessful);
        assertEquals(0, flyway.migrate().migrationsExecuted);
    }

    @Test
    void seededAccountsCanBeLoadedWithCurrentRolesAndHashedPasswords() {
        assertEquals(LocalDemoDataInitializer.Result.CREATED, initializer.initialize("Demo-test-password-123"));
        var manager = users.findByUsername("  DEMO.MANAGER  ").orElseThrow();
        assertEquals(AccountStatus.ACTIVE, manager.status());
        assertEquals(java.util.Set.of("EMPLOYEE", "DEPARTMENT_MANAGER"), manager.roleCodes());
        assertTrue(passwords.matches("Demo-test-password-123", manager.passwordHash()));
        assertFalse(manager.toString().contains(manager.passwordHash()));
        assertTrue(users.findByUsername("missing").isEmpty());
        assertTrue(users.findByUsername(null).isEmpty());
        assertTrue(users.findByUsername(" ' OR 1=1 --").isEmpty());
        assertEquals(manager.id(), jdbc.queryForObject(
                "SELECT manager_user_id FROM department WHERE code = 'RD'", Long.class));
        jdbc.update("UPDATE `role` SET status = 'DISABLED' WHERE role_code = 'DEPARTMENT_MANAGER'");
        assertEquals(java.util.Set.of("EMPLOYEE"), users.findByUsername("demo.manager").orElseThrow().roleCodes());
        jdbc.update("UPDATE user_account SET status = 'DISABLED' WHERE id = ?", manager.id());
        assertEquals(AccountStatus.DISABLED, users.findByUsername("demo.manager").orElseThrow().status());
    }

    @Test
    void rerunNeverDuplicatesResetsPasswordOrGrantsMoreRoles() {
        initializer.initialize("Demo-test-password-123");
        String original = users.findByUsername("demo.admin").orElseThrow().passwordHash();
        jdbc.update("DELETE FROM user_role WHERE role_id = (SELECT id FROM `role` WHERE role_code = 'SYSTEM_ADMIN')");
        assertEquals(LocalDemoDataInitializer.Result.SKIPPED_EXISTING_USERS,
                initializer.initialize("Another-test-password-456"));
        assertEquals(5L, count("user_account"));
        assertEquals(original, users.findByUsername("demo.admin").orElseThrow().passwordHash());
        assertEquals(java.util.Set.of("EMPLOYEE"), users.findByUsername("demo.admin").orElseThrow().roleCodes());
    }

    @Test
    void constraintsRejectDuplicatesInvalidReferencesAndInvalidStates() {
        initializer.initialize("Demo-test-password-123");
        var employee = users.findByUsername("demo.employee").orElseThrow();
        String hash = employee.passwordHash();
        long department = employee.departmentId();
        assertThrows(DataIntegrityViolationException.class,
                () -> insert("DEMO.EMPLOYEE", "other@example.invalid", hash, department, "ACTIVE"));
        assertThrows(DataIntegrityViolationException.class,
                () -> insert("other", "DEMO.EMPLOYEE@EXAMPLE.INVALID", hash, department, "ACTIVE"));
        assertThrows(DataIntegrityViolationException.class,
                () -> insert("bad-department", "bad@example.invalid", hash, 999999L, "ACTIVE"));
        assertCheckViolation(
                () -> insert("active-no-department", "active@example.invalid", hash, null, "ACTIVE"));
        assertCheckViolation(
                () -> insert("plaintext", "plaintext@example.invalid", "plain-password", department, "ACTIVE"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO user_role (user_id, role_id) SELECT user_id, role_id FROM user_role LIMIT 1"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO user_role (user_id, role_id) VALUES (?, ?)", employee.id(), 999999L));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("DELETE FROM department WHERE id = ?", department));
        insert("pending", "pending@example.invalid", hash, null, "PENDING_DEPARTMENT");
        assertNull(users.findByUsername("pending").orElseThrow().departmentId());
    }

    @Test
    void invalidConfigurationAndMidwayFailureLeaveNoPartialUsers() {
        assertThrows(IllegalArgumentException.class, () -> initializer.initialize(""));
        assertEquals(0L, count("user_account"));
        jdbc.update("UPDATE `role` SET status = 'DISABLED' WHERE role_code = 'FINANCE_APPROVER'");
        assertThrows(RuntimeException.class, () -> initializer.initialize("Demo-test-password-123"));
        assertEquals(0L, count("user_account"));
        assertEquals(0L, count("user_role"));
        assertNull(jdbc.queryForObject("SELECT manager_user_id FROM department WHERE code = 'RD'", Long.class));
    }

    @Test
    void existingNonDemoUsersAreNeverModified() {
        insert("existing", "existing@example.invalid", passwords.hash("Existing-password-123"), null, "PENDING_DEPARTMENT");
        assertEquals(LocalDemoDataInitializer.Result.SKIPPED_EXISTING_USERS,
                initializer.initialize("Demo-test-password-123"));
        assertEquals(1L, count("user_account"));
        assertEquals(0L, count("user_role"));
    }

    private long count(String table) {
        // 表名仅由本测试源码中的常量提供。
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private void assertCheckViolation(org.junit.jupiter.api.function.Executable action) {
        var failure = assertThrows(org.springframework.dao.DataAccessException.class, action);
        // MySQL CHECK 错误为 HY000 / 3819，不同驱动不一定映射成 DataIntegrityViolationException。
        var sql = assertInstanceOf(java.sql.SQLException.class, failure.getMostSpecificCause());
        assertEquals(3819, sql.getErrorCode());
    }

    private void insert(String username, String email, String hash, Long department, String status) {
        jdbc.update("""
                INSERT INTO user_account (username, email_normalized, display_name, password_hash, department_id, status)
                VALUES (?, ?, 'test user', ?, ?, ?)
                """, username, email, hash, department, status);
    }
}
