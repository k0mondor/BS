package com.bs.approval;

import com.bs.approval.application.identity.AuthService;
import com.bs.approval.application.travel.ApprovalService;
import com.bs.approval.application.travel.NotificationService;
import com.bs.approval.application.travel.SubmissionService;
import com.bs.approval.application.travel.TravelService;
import com.bs.approval.domain.travel.ApprovalStore;
import com.bs.approval.domain.travel.ApprovalStore.Action;
import com.bs.approval.domain.travel.TravelDraft;
import com.bs.approval.domain.travel.TravelFailure;
import com.bs.approval.domain.travel.WorkflowStore;
import com.bs.approval.infrastructure.identity.LocalDemoDataInitializer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"approval.reminders.enabled=false","approval.demo.enabled=false", "approval.files.cleanup-enabled=false",
        "approval.auth.secret=YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXowMTIzNDU2Nzg="})
@ActiveProfiles({"mysql", "local"})
@AutoConfigureMockMvc
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ApprovalIT {
    private static final String PASSWORD = "Demo-test-password-123";
    private static final Path ROOT = Path.of(System.getProperty("java.io.tmpdir"), "bs-approval-it-" + UUID.randomUUID())
            .toAbsolutePath().normalize();
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse(
            System.getProperty("test.mysql.image", "mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
            .withDatabaseName("approval_test").withUsername("approval_test").withPassword("test-only-password");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("approval.files.root", ROOT::toString);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService auth;
    @Autowired TravelService travel;
    @Autowired SubmissionService submissions;
    @Autowired ApprovalService approvals;
    @Autowired NotificationService notifications;
    @Autowired LocalDemoDataInitializer initializer;
    @Autowired MockMvc mvc;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    com.bs.approval.infrastructure.travel.JdbcApprovalStore storeSpy;
    private String employee;
    private String manager;
    private String finance;
    private String leader;
    private String admin;

    @BeforeEach
    void resetOnlyIsolatedTestDatabase() {
        jdbc.update("DELETE FROM receipt_warning");
        jdbc.update("DELETE FROM receipt_fingerprint");
        jdbc.update("DELETE FROM receipt_identity");
        jdbc.update("DELETE FROM task_reminder");
        jdbc.update("DELETE FROM task_delegation");
        jdbc.update("DELETE FROM task_delegation_request");
        jdbc.update("DELETE FROM approval_vote");
        jdbc.update("DELETE FROM fixed_rule_audit");
        jdbc.update("DELETE FROM fixed_rule_group");
        jdbc.update("UPDATE current_travel_rule SET version_id=1 WHERE id=1");
        for (String table : List.of("approval_operation", "submission_idempotency", "user_notification", "business_outbox",
                "approval_history", "approval_task", "submission_snapshot", "application_attachment", "approval_application",
                "department_confirmation_audit", "login_session", "travel_approver_substitute")) jdbc.update("DELETE FROM " + table);
        jdbc.update("UPDATE travel_rule_version SET finance_user_id=NULL,leader_user_id=NULL");
        jdbc.update("UPDATE department SET manager_user_id=NULL,status='ACTIVE'");
        jdbc.update("DELETE FROM user_role");
        jdbc.update("DELETE FROM user_account");
        jdbc.update("UPDATE `role` SET status='ACTIVE'");
        initializer.initialize(PASSWORD);
        employee = login("demo.employee");
        manager = login("demo.manager");
        finance = login("demo.finance");
        leader = login("demo.leader");
        admin = login("demo.admin");
    }

    @AfterAll
    static void removeEmptyGeneratedDirectory() throws Exception {
        assertTrue(ROOT.startsWith(Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize()));
        assertTrue(ROOT.getFileName().toString().startsWith("bs-approval-it-"));
        Files.deleteIfExists(ROOT); // 本测试不上传文件，拒绝递归删除任何意外内容。
    }

    @Test
    void databaseSessionAndRefreshExpiryUseUtc() {
        assertEquals("+00:00", jdbc.queryForObject("SELECT @@session.time_zone", String.class));
        long remaining = jdbc.queryForObject("""
                SELECT TIMESTAMPDIFF(SECOND,UTC_TIMESTAMP(),expires_at) FROM login_session WHERE session_id=?
                """, Long.class, employee);
        assertTrue(remaining >= 604790 && remaining <= 604800, "刷新会话应接近七天，不能因主机时区偏移八小时");
    }

    @Test
    void threeStageWorkflowActivatesOneTaskAndEndsWithFrozenHistory() {
        var submitted = submit(1000000L);
        var first = approvals.task(manager, "demo.manager", submitted.firstTaskId());
        assertEquals(1, first.applicationVersion());
        assertNotNull(first.activatedAt());
        var approvedFirst = decide(manager, "demo.manager", first, Action.APPROVE, "同意", "stage-one-approve");
        assertEquals("IN_REVIEW", approvedFirst.status());
        assertEquals(1L, pendingCount(submitted.applicationId()));
        var second = approvals.task(finance, "demo.finance", approvedFirst.nextTaskId());
        assertEquals(1, second.version());
        var approvedSecond = decide(finance, "demo.finance", second, Action.APPROVE, "预算合理", "stage-two-approve");
        var third = approvals.task(leader, "demo.leader", approvedSecond.nextTaskId());
        var result = decide(leader, "demo.leader", third, Action.APPROVE, null, "stage-three-approve");
        assertEquals("APPROVED", result.status());
        assertEquals(4, result.applicationVersion());
        assertEquals(0L, pendingCount(submitted.applicationId()));
        assertNotNull(travel.detail(employee, "demo.employee", submitted.applicationId()).endedAt());
        assertNotNull(jdbc.queryForObject("SELECT ended_at FROM approval_application WHERE id=?", LocalDateTime.class, submitted.applicationId()));
        assertEquals(1, approvals.tasks(manager, "demo.manager", "DONE", 1, 20).items().size());
        jdbc.update("UPDATE user_account SET display_name='变更名字' WHERE username='demo.manager'");
        var history = approvals.history(employee, "demo.employee", submitted.applicationId(), 1, 20).items();
        assertEquals(List.of("SUBMITTED", "APPROVE", "APPROVE", "APPROVE"), history.stream().map(ApprovalStore.History::action).toList());
        assertEquals("演示部门负责人", history.get(1).actorName());
        assertEquals("同意", history.get(1).comment());
        conflict(() -> approvals.withdraw(employee, "demo.employee", submitted.applicationId(), 4, null, "after-final-withdraw"));
        assertEquals(3, notifications.unreadCount(employee, "demo.employee"));
    }

    @Test
    void rejectionRequiresReasonAndCancelsRemainingNodes() {
        var submitted = submit(1000000L);
        var task = approvals.task(manager, "demo.manager", submitted.firstTaskId());
        assertEquals(TravelFailure.Kind.INVALID, assertThrows(TravelFailure.class,
                () -> decide(manager, "demo.manager", task, Action.REJECT, "  ", "reject-no-reason")).kind());
        var result = decide(manager, "demo.manager", task, Action.REJECT, "材料不完整", "reject-with-reason");
        assertEquals("REJECTED", result.status());
        assertEquals(List.of("REJECTED", "CANCELLED", "CANCELLED"), statuses(submitted.applicationId()));
        assertEquals(1, approvals.tasks(finance, "demo.finance", "CANCELLED", 1, 20).items().size());
        assertTrue(approvals.tasks(finance, "demo.finance", "DONE", 1, 20).items().isEmpty());
        assertEquals(result, decide(manager, "demo.manager", task, Action.REJECT, "材料不完整", "reject-with-reason"));
        conflict(() -> decide(manager, "demo.manager", task, Action.REJECT, "不同原因", "reject-with-reason"));
    }

    @Test
    void withdrawAfterIntermediateApprovalPreservesCompletedNodesAndInvalidatesOldVersion() {
        var submitted = submit(1000000L);
        var task = approvals.task(manager, "demo.manager", submitted.firstTaskId());
        decide(manager, "demo.manager", task, Action.APPROVE, null, "intermediate-approve");
        conflict(() -> approvals.withdraw(employee, "demo.employee", submitted.applicationId(), 1, null, "stale-withdraw"));
        var result = approvals.withdraw(employee, "demo.employee", submitted.applicationId(), 2, "行程取消", "updated-withdraw");
        assertEquals("WITHDRAWN", result.status());
        assertEquals(List.of("APPROVED", "CANCELLED", "CANCELLED"), statuses(submitted.applicationId()));
        assertEquals(result, approvals.withdraw(employee, "demo.employee", submitted.applicationId(), 2, "行程取消", "updated-withdraw"));
        assertEquals(2, notifications.unreadCount(finance, "demo.finance")); // 激活通知与撤回通知。
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 20, 100})
    void competingApprovalsHaveOneWinner(int concurrency) throws Exception {
        var submitted = submit(0L);
        var task = approvals.task(manager, "demo.manager", submitted.firstTaskId());
        var outcomes = race(concurrency, index -> attempt(() -> decide(manager, "demo.manager", task,
                Action.APPROVE, null, "competing-approve-" + index)));
        assertEquals(1, outcomes.stream().filter(Boolean::booleanValue).count());
        assertEquals("APPROVED", travel.detail(employee, "demo.employee", submitted.applicationId()).status());
        assertEquals(1L, count("approval_operation"));
        assertEquals(2L, count("approval_history"));
        assertEquals(2L, count("business_outbox"));
    }

    @Test
    void concurrentIdenticalKeysReplaySameResultAndChangedPayloadConflicts() throws Exception {
        var submitted = submit(0L);
        var task = approvals.task(manager, "demo.manager", submitted.firstTaskId());
        var results = race(20, index -> decide(manager, "demo.manager", task, Action.APPROVE, "同意", "same-decision-key"));
        assertTrue(results.stream().allMatch(results.getFirst()::equals));
        conflict(() -> decide(manager, "demo.manager", task, Action.APPROVE, "修改意见", "same-decision-key"));
        assertEquals(1L, count("approval_operation"));
        assertEquals(2L, count("approval_history"));
    }

    @Test
    void approvalVersusWithdrawalAndRejectionEachHaveOneValidResult() throws Exception {
        var submitted = submit(0L);
        var task = approvals.task(manager, "demo.manager", submitted.firstTaskId());
        var approveWithdraw = race(2, index -> attempt(() -> index == 0
                ? decide(manager, "demo.manager", task, Action.APPROVE, null, "approve-versus-withdraw")
                : approvals.withdraw(employee, "demo.employee", submitted.applicationId(), 1, null, "withdraw-versus-approve")));
        assertEquals(1, approveWithdraw.stream().filter(Boolean::booleanValue).count());
        assertEquals(0L, pendingCount(submitted.applicationId()));
        var second = submit(0L);
        var secondTask = approvals.task(manager, "demo.manager", second.firstTaskId());
        var approveReject = race(2, index -> attempt(() -> decide(manager, "demo.manager", secondTask,
                index == 0 ? Action.APPROVE : Action.REJECT, "审核意见", "approve-reject-race-" + index)));
        assertEquals(1, approveReject.stream().filter(Boolean::booleanValue).count());
        assertEquals(4L, count("approval_history"));
    }

    @Test
    void currentAssignmentRoleAndVersionsAreAlwaysChecked() {
        var submitted = submit(1000000L);
        var first = approvals.task(manager, "demo.manager", submitted.firstTaskId());
        assertEquals(TravelFailure.Kind.NOT_FOUND, assertThrows(TravelFailure.class,
                () -> approvals.task(admin, "demo.admin", first.id())).kind());
        assertThrows(TravelFailure.class, () -> approvals.history(admin, "demo.admin", submitted.applicationId(), 1, 20));
        assertThrows(TravelFailure.class, () -> approvals.withdraw(admin, "demo.admin", submitted.applicationId(), 1, null, "admin-not-owner"));
        var waitingId = jdbc.queryForObject("SELECT id FROM approval_task WHERE application_id=? AND sequence_no=2", String.class, submitted.applicationId());
        var waiting = approvals.task(finance, "demo.finance", waitingId);
        conflict(() -> decide(finance, "demo.finance", waiting, Action.APPROVE, null, "cannot-skip-stage"));
        conflict(() -> approvals.decide(manager, "demo.manager", first.id(), Action.APPROVE, 1, 99, null, "wrong-task-version"));
        jdbc.update("UPDATE `role` SET status='DISABLED' WHERE role_code='DEPARTMENT_MANAGER'");
        assertEquals(TravelFailure.Kind.FORBIDDEN, assertThrows(TravelFailure.class,
                () -> decide(manager, "demo.manager", first, Action.APPROVE, null, "role-was-revoked")).kind());
        assertEquals(0L, count("approval_operation"));
    }

    @Test
    void disabledNextApproverBlocksActivationAndOnePendingConstraintIsEnforced() {
        var submitted = submit(1000000L);
        var first = approvals.task(manager, "demo.manager", submitted.firstTaskId());
        jdbc.update("UPDATE user_account SET status='DISABLED' WHERE username='demo.finance'");
        conflict(() -> decide(manager, "demo.manager", first, Action.APPROVE, null, "disabled-next-person"));
        assertEquals("PENDING", approvals.task(manager, "demo.manager", first.id()).status());
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "UPDATE approval_task SET status='PENDING' WHERE application_id=? AND sequence_no=2", submitted.applicationId()));
        assertEquals(1L, pendingCount(submitted.applicationId()));
    }

    @Test
    void outboxFailureRollsBackTaskActivationHistoryNotificationsAndIdempotency() {
        var submitted = submit(1000000L);
        var task = approvals.task(manager, "demo.manager", submitted.firstTaskId());
        jdbc.execute("ALTER TABLE business_outbox ADD CONSTRAINT ck_test_approval_outbox CHECK (event_type<>'APPROVAL_APPROVE')");
        try {
            assertThrows(DataAccessException.class,
                    () -> decide(manager, "demo.manager", task, Action.APPROVE, "同意", "approval-failure-key"));
            assertEquals(List.of("PENDING", "WAITING", "WAITING"), statuses(submitted.applicationId()));
            assertEquals(1, travel.detail(employee, "demo.employee", submitted.applicationId()).version());
            assertEquals(1L, count("approval_history"));
            assertEquals(1L, count("user_notification"));
            assertEquals(0L, count("approval_operation"));
        } finally {
            jdbc.execute("ALTER TABLE business_outbox DROP CHECK ck_test_approval_outbox");
        }
        assertEquals("IN_REVIEW", decide(manager, "demo.manager", task, Action.APPROVE, "同意", "approval-failure-key").status());
    }

    @Test
    void lockErrorAfterWritesRollsBackBeforeRetryingInANewTransaction() {
        var submitted = submit(0L);
        var task = approvals.task(manager, "demo.manager", submitted.firstTaskId());
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) {
                throw new org.springframework.dao.CannotAcquireLockException("injected lock timeout",
                        new java.sql.SQLException("test lock", "HY000", 1205));
            }
            return invocation.callRealMethod();
        }).when(storeSpy).event(org.mockito.ArgumentMatchers.eq(Action.APPROVE),
                org.mockito.ArgumentMatchers.any(ApprovalStore.Result.class), org.mockito.ArgumentMatchers.anyList());
        var result = decide(manager, "demo.manager", task, Action.APPROVE, "同意", "retry-after-rollback");
        assertEquals(2, attempts.get());
        assertEquals("APPROVED", result.status());
        assertEquals(2, result.applicationVersion());
        assertEquals(1L, count("approval_operation"));
        assertEquals(2L, count("approval_history"));
        assertEquals(2L, count("business_outbox"));
        assertEquals(2L, count("user_notification"));
    }

    @Test
    void onePersonCanReceiveDifferentRoleTasksWithoutNotificationDeduplicationCollisions() {
        long managerId = userId("demo.manager");
        jdbc.update("INSERT INTO user_role(user_id,role_id) SELECT ?,id FROM `role` WHERE role_code IN ('FINANCE_APPROVER','COMPANY_LEADER')", managerId);
        jdbc.update("UPDATE travel_rule_version SET finance_user_id=?,leader_user_id=? WHERE id=1", managerId, managerId);
        var submitted = submit(1000000L);
        String taskId = submitted.firstTaskId();
        for (int index = 0; index < 3; index++) {
            var result = decide(manager, "demo.manager", approvals.task(manager, "demo.manager", taskId),
                    Action.APPROVE, null, "multi-role-stage-" + index);
            taskId = result.nextTaskId();
        }
        assertEquals(3, notifications.unreadCount(manager, "demo.manager"));
        assertEquals(3, approvals.tasks(manager, "demo.manager", "DONE", 1, 20).items().size());
        assertEquals("APPROVED", travel.detail(employee, "demo.employee", submitted.applicationId()).status());
    }

    @Test
    void notificationPaginationIsolationAndConcurrentMarkReadAreIdempotent() throws Exception {
        submit(0L);
        submit(0L);
        var first = notifications.list(manager, "demo.manager", true, 1, 1);
        var second = notifications.list(manager, "demo.manager", true, 2, 1);
        assertTrue(first.hasNext());
        assertFalse(second.hasNext());
        assertNotEquals(first.items().getFirst().id(), second.items().getFirst().id());
        String id = first.items().getFirst().id();
        assertTrue(notifications.list(admin, "demo.admin", false, 1, 20).items().isEmpty());
        assertThrows(TravelFailure.class, () -> notifications.markRead(admin, "demo.admin", id));
        var results = race(10, index -> notifications.markRead(manager, "demo.manager", id));
        assertTrue(results.stream().allMatch(results.getFirst()::equals));
        assertEquals(1, notifications.unreadCount(manager, "demo.manager"));
        assertEquals(results.getFirst(), notifications.markRead(manager, "demo.manager", id));
    }

    @Test
    void httpTaskAndNotificationContractsRejectInvalidRequests() throws Exception {
        var submitted = submit(0L);
        String token = auth.login("demo.manager", PASSWORD).accessToken();
        mvc.perform(get("/api/v1/tasks")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/tasks").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].id").value(submitted.firstTaskId()));
        mvc.perform(post("/api/v1/tasks/" + submitted.firstTaskId() + "/reject").header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", "http-reject-empty").contentType("application/json")
                .content("{\"expectedVersion\":1,\"expectedTaskVersion\":0}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/tasks/" + submitted.firstTaskId() + "/approve").header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", "http-approve-valid").contentType("application/json")
                .content("{\"expectedVersion\":1,\"expectedTaskVersion\":0,\"comment\":\"同意\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("APPROVED"));
        mvc.perform(get("/api/v1/notifications/unread-count").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.count").value(1));
        mvc.perform(get("/api/v1/tasks").param("size", "101").header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
    }

    private WorkflowStore.Submitted submit(long budget) {
        var draft = new TravelDraft("差旅闭环", "上海", "北京", LocalDateTime.of(2026, 12, 2, 9, 0),
                LocalDateTime.of(2026, 12, 3, 18, 0), "客户沟通", null, "高铁", budget, null);
        String id = travel.create(employee, "demo.employee", draft).id();
        return submissions.submit(employee, "demo.employee", id, 0, "submit-" + UUID.randomUUID());
    }

    private ApprovalStore.Result decide(String session, String username, ApprovalStore.TaskView task, Action action, String comment, String key) {
        return approvals.decide(session, username, task.id(), action, task.applicationVersion(), task.version(), comment, key);
    }

    private String login(String username) {
        auth.login(username, PASSWORD);
        return jdbc.queryForObject("SELECT s.session_id FROM login_session s JOIN user_account u ON u.id=s.user_id WHERE u.username=?",
                String.class, username);
    }

    private long userId(String username) { return jdbc.queryForObject("SELECT id FROM user_account WHERE username=?", Long.class, username); }
    private long count(String table) { return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class); }
    private long pendingCount(String id) { return jdbc.queryForObject("SELECT COUNT(*) FROM approval_task WHERE application_id=? AND status='PENDING'", Long.class, id); }
    private List<String> statuses(String id) { return jdbc.queryForList("SELECT status FROM approval_task WHERE application_id=? ORDER BY sequence_no", String.class, id); }

    private static void conflict(org.junit.jupiter.api.function.Executable action) {
        assertEquals(TravelFailure.Kind.CONFLICT, assertThrows(TravelFailure.class, action).kind());
    }

    private static boolean attempt(java.util.function.Supplier<ApprovalStore.Result> operation) {
        try { operation.get(); return true; }
        catch (TravelFailure failure) { assertEquals(TravelFailure.Kind.CONFLICT, failure.kind()); return false; }
    }

    private static <T> List<T> race(int concurrency, IntFunction<T> operation) throws Exception {
        try (var pool = Executors.newFixedThreadPool(concurrency)) {
            var gate = new CountDownLatch(1);
            var futures = new java.util.ArrayList<java.util.concurrent.Future<T>>();
            for (int index = 0; index < concurrency; index++) {
                final int number = index;
                futures.add(pool.submit(() -> { gate.await(); return operation.apply(number); }));
            }
            gate.countDown();
            var results = new java.util.ArrayList<T>();
            for (var future : futures) results.add(future.get(30, TimeUnit.SECONDS));
            return results;
        }
    }
}
