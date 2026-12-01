package com.bs.approval;

import com.bs.approval.application.identity.AuthService;
import com.bs.approval.application.travel.AttachmentCleanup;
import com.bs.approval.application.travel.AttachmentService;
import com.bs.approval.application.travel.SubmissionService;
import com.bs.approval.application.travel.TravelService;
import com.bs.approval.domain.travel.StorageFailure;
import com.bs.approval.domain.travel.TravelDraft;
import com.bs.approval.domain.travel.TravelFailure;
import com.bs.approval.domain.travel.WorkflowStore;
import com.bs.approval.infrastructure.identity.LocalDemoDataInitializer;
import com.bs.approval.infrastructure.travel.LocalPrivateFiles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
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
        "approval.files.max-file-bytes=128", "approval.files.max-total-bytes=200", "approval.files.max-count=2",
        "approval.auth.secret=YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXowMTIzNDU2Nzg="})
@ActiveProfiles({"mysql", "local"})
@AutoConfigureMockMvc
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SubmissionIT {
    private static final String PASSWORD = "Demo-test-password-123";
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jwioAAAAASUVORK5CYII=");
    private static final Path ROOT = Path.of(System.getProperty("java.io.tmpdir"), "bs-submission-it-" + UUID.randomUUID())
            .toAbsolutePath().normalize();

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse(
            System.getProperty("test.mysql.image", "mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
            .withDatabaseName("submission_test").withUsername("submission_test").withPassword("test-only-password");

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
    @Autowired AttachmentService attachments;
    @Autowired AttachmentCleanup cleanup;
    @Autowired SubmissionService submissions;
    @Autowired LocalDemoDataInitializer initializer;
    @Autowired MockMvc mvc;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    private String session;

    @BeforeEach
    void resetIsolatedDatabaseAndPrivateTestFiles() throws Exception {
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
        for (String table : List.of("approval_operation", "submission_idempotency", "user_notification", "business_outbox", "approval_history",
                "approval_task", "submission_snapshot", "application_attachment", "approval_application",
                "department_confirmation_audit", "login_session", "travel_approver_substitute")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("UPDATE current_travel_rule SET version_id=1 WHERE id=1");
        jdbc.update("DELETE FROM travel_rule_version WHERE id<>1");
        jdbc.update("UPDATE travel_rule_version SET threshold_cents=1000000,finance_user_id=NULL,leader_user_id=NULL");
        jdbc.update("UPDATE department SET manager_user_id=NULL,status='ACTIVE'");
        jdbc.update("DELETE FROM user_role");
        jdbc.update("DELETE FROM user_account");
        jdbc.update("UPDATE `role` SET status='ACTIVE'");
        deleteTestFiles();
        initializer.initialize(PASSWORD);
        session = login("demo.employee");
    }

    @AfterAll
    static void removeOnlyGeneratedTestDirectory() throws Exception {
        deleteTestFiles();
        Files.deleteIfExists(ROOT);
    }

    private static void deleteTestFiles() throws Exception {
        if (!Files.exists(ROOT)) return;
        assertTrue(ROOT.startsWith(Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize()));
        assertTrue(ROOT.getFileName().toString().startsWith("bs-submission-it-"));
        try (var paths = Files.list(ROOT)) {
            for (Path path : paths.toList()) {
                assertEquals(ROOT, path.getParent());
                assertTrue(path.getFileName().toString().matches("[0-9a-f-]{36}"));
                Files.delete(path);
            }
        }
    }

    @Test
    void thresholdBoundaryCreatesSequentialTasksAndImmutableSnapshots() {
        String low = draft(999999L);
        assertEquals(1, submissions.submit(session, "demo.employee", low, 0, "threshold-low").nodeCount());
        String high = draft(1000000L);
        var result = submissions.submit(session, "demo.employee", high, 0, "threshold-high");
        assertEquals(3, result.nodeCount());
        assertEquals(List.of("PENDING", "WAITING", "WAITING"), jdbc.queryForList(
                "SELECT status FROM approval_task WHERE application_id=? ORDER BY sequence_no", String.class, high));
        var before = submissions.snapshot(session, "demo.employee", high);
        assertTrue(before.businessJson().contains("客户拜访"));
        assertTrue(before.routeJson().contains("FINANCE_APPROVER"));
        assertEquals(com.bs.approval.domain.travel.Digests.sha256((before.businessJson() + "\n" + before.routeJson())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)), before.sha256());
        jdbc.update("INSERT INTO travel_rule_version(id,threshold_cents) VALUES (2,99999999)");
        jdbc.update("UPDATE current_travel_rule SET version_id=2");
        jdbc.update("UPDATE department SET manager_user_id=? WHERE code='RD'", userId("demo.admin"));
        jdbc.update("UPDATE user_account SET display_name='新名字' WHERE username='demo.finance'");
        assertEquals(before, submissions.snapshot(session, "demo.employee", high));
        assertEquals(2L, count("business_outbox"));
        assertEquals(2L, count("user_notification"));
    }

    @Test
    void replayUsesOriginalResultAndRejectsChangedPayloadOrResource() {
        String id = draft(0L);
        var result = submissions.submit(session, "demo.employee", id, 0, "repeat-submit");
        assertEquals(result, submissions.submit(session, "demo.employee", id, 0, "repeat-submit"));
        conflict(() -> submissions.submit(session, "demo.employee", id, 1, "repeat-submit"));
        String other = draft(0L);
        conflict(() -> submissions.submit(session, "demo.employee", other, 0, "repeat-submit"));
        assertEquals(1L, count("approval_task"));
        assertEquals(1L, count("approval_history"));
    }

    @Test
    void concurrentSameKeyReturnsSameResultAndDifferentKeysCannotDoubleSubmit() throws Exception {
        String firstId = draft(1000000L);
        var same = race(() -> submissions.submit(session, "demo.employee", firstId, 0, "same-key-race"));
        assertEquals(same.getFirst(), same.getLast());
        assertEquals(3L, count("approval_task"));
        String secondId = draft(0L);
        var counter = new java.util.concurrent.atomic.AtomicInteger();
        var different = race(() -> {
            try {
                submissions.submit(session, "demo.employee", secondId, 0, "different-key-" + counter.incrementAndGet());
                return true;
            } catch (TravelFailure failure) {
                assertEquals(TravelFailure.Kind.CONFLICT, failure.kind());
                return false;
            }
        });
        assertNotEquals(different.getFirst(), different.getLast());
        assertEquals(4L, count("approval_task"));
        assertEquals(2L, count("submission_idempotency"));
    }

    @Test
    void incompleteDraftMissingApproverDisabledAccountAndRevokedRoleLeaveDraftIntact() {
        var empty = new TravelDraft(null, null, null, null, null, null, null, null, null, null);
        String incomplete = travel.create(session, "demo.employee", empty).id();
        assertEquals(TravelFailure.Kind.INVALID, assertThrows(TravelFailure.class,
                () -> submissions.submit(session, "demo.employee", incomplete, 0, "incomplete-draft")).kind());
        String id = draft(1000000L);
        jdbc.update("UPDATE travel_rule_version SET leader_user_id=NULL WHERE id=1");
        conflict(() -> submissions.submit(session, "demo.employee", id, 0, "missing-leader"));
        jdbc.update("UPDATE travel_rule_version SET leader_user_id=? WHERE id=1", userId("demo.leader"));
        jdbc.update("UPDATE user_account SET status='DISABLED' WHERE username='demo.finance'");
        conflict(() -> submissions.submit(session, "demo.employee", id, 0, "disabled-finance"));
        jdbc.update("UPDATE user_account SET status='ACTIVE' WHERE username='demo.finance'");
        jdbc.update("UPDATE `role` SET status='DISABLED' WHERE role_code='FINANCE_APPROVER'");
        conflict(() -> submissions.submit(session, "demo.employee", id, 0, "revoked-finance"));
        assertEquals("DRAFT", travel.detail(session, "demo.employee", id).status());
        assertEquals(0L, count("submission_idempotency"));
        assertEquals(0L, count("submission_snapshot"));
    }

    @Test
    void selfApprovalRequiresConfiguredAuthorizedSubstitute() {
        String managerSession = login("demo.manager");
        String id = travel.create(managerSession, "demo.manager", completeDraft(0L)).id();
        conflict(() -> submissions.submit(managerSession, "demo.manager", id, 0, "self-without-substitute"));
        jdbc.update("INSERT INTO travel_approver_substitute VALUES (1,?,?)", userId("demo.manager"), userId("demo.admin"));
        conflict(() -> submissions.submit(managerSession, "demo.manager", id, 0, "substitute-without-role"));
        jdbc.update("""
                INSERT INTO user_role(user_id,role_id) SELECT ?,id FROM `role` WHERE role_code='DEPARTMENT_MANAGER'
                """, userId("demo.admin"));
        var result = submissions.submit(managerSession, "demo.manager", id, 0, "self-with-substitute");
        assertEquals(1, result.nodeCount());
        assertEquals(userId("demo.admin"), jdbc.queryForObject("SELECT approver_id FROM approval_task WHERE id=?",
                Long.class, result.firstTaskId()));
        assertTrue(submissions.snapshot(managerSession, "demo.manager", id).routeJson().contains("\"substituted\":true"));
    }

    @Test
    void failureWritingOutboxRollsBackEverySubmissionFactAndCanRetrySameKey() {
        String id = draft(1000000L);
        jdbc.execute("ALTER TABLE business_outbox ADD CONSTRAINT ck_test_outbox CHECK (event_type<>'TRAVEL_SUBMITTED')");
        try {
            assertThrows(DataAccessException.class,
                    () -> submissions.submit(session, "demo.employee", id, 0, "outbox-rollback"));
            for (String table : List.of("submission_snapshot", "approval_task", "approval_history", "user_notification",
                    "business_outbox", "submission_idempotency")) assertEquals(0L, count(table), table);
            assertEquals("DRAFT", travel.detail(session, "demo.employee", id).status());
            assertEquals(0, travel.detail(session, "demo.employee", id).version());
        } finally {
            jdbc.execute("ALTER TABLE business_outbox DROP CHECK ck_test_outbox");
        }
        assertEquals(3, submissions.submit(session, "demo.employee", id, 0, "outbox-rollback").nodeCount());
    }

    @Test
    void repeatedApproverForDifferentRolesKeepsOrderedNodes() {
        long manager = userId("demo.manager");
        jdbc.update("""
                INSERT INTO user_role(user_id,role_id) SELECT ?,id FROM `role`
                WHERE role_code IN ('FINANCE_APPROVER','COMPANY_LEADER')
                """, manager);
        jdbc.update("UPDATE travel_rule_version SET finance_user_id=?,leader_user_id=? WHERE id=1", manager, manager);
        String id = draft(1000000L);
        assertEquals(3, submissions.submit(session, "demo.employee", id, 0, "multiple-roles").nodeCount());
        assertEquals(List.of(manager, manager, manager), jdbc.queryForList(
                "SELECT approver_id FROM approval_task WHERE application_id=? ORDER BY sequence_no", Long.class, id));
    }

    @Test
    void corruptedAttachmentBlocksSubmissionButDoesNotInvalidateSuccessfulReplay() throws Exception {
        String id = draft(0L);
        var file = upload(id, 0, "proof.png", PNG);
        Files.write(ROOT.resolve(file.attachment().id()), new byte[] {1, 2, 3});
        assertThrows(StorageFailure.class, () -> submissions.submit(session, "demo.employee", id, 1, "corrupt-file-key"));
        assertEquals("DRAFT", travel.detail(session, "demo.employee", id).status());
        assertEquals(0L, count("submission_idempotency"));
        Files.write(ROOT.resolve(file.attachment().id()), PNG);
        var result = submissions.submit(session, "demo.employee", id, 1, "corrupt-file-key");
        Files.delete(ROOT.resolve(file.attachment().id()));
        assertEquals(result, submissions.submit(session, "demo.employee", id, 1, "corrupt-file-key"));
        assertNotNull(travel.detail(session, "demo.employee", id).submittedAt());
    }

    @Test
    void attachmentOwnershipAndSubmittedTaskAuthorizationFreezeMaterials() {
        String id = draft(1000000L);
        var uploaded = upload(id, 0, "凭证.png", PNG);
        assertEquals(1, uploaded.version());
        assertArrayEquals(PNG, attachments.download(session, "demo.employee", uploaded.attachment().id()).content());
        String manager = login("demo.manager");
        assertThrows(TravelFailure.class, () -> attachments.download(manager, "demo.manager", uploaded.attachment().id()));
        String admin = login("demo.admin");
        assertThrows(TravelFailure.class, () -> attachments.download(admin, "demo.admin", uploaded.attachment().id()));
        submissions.submit(session, "demo.employee", id, 1, "with-attachment");
        assertArrayEquals(PNG, attachments.download(manager, "demo.manager", uploaded.attachment().id()).content());
        assertEquals("IN_REVIEW", travel.detail(manager, "demo.manager", id).status());
        assertThrows(TravelFailure.class, () -> attachments.download(admin, "demo.admin", uploaded.attachment().id()));
        conflict(() -> upload(id, 2, "new.png", PNG));
        conflict(() -> attachments.remove(session, "demo.employee", id, uploaded.attachment().id(), 2));
        conflict(() -> travel.update(session, "demo.employee", id, 2, completeDraft(1L)));
        assertTrue(submissions.snapshot(session, "demo.employee", id).businessJson().contains(uploaded.attachment().sha256()));
    }

    @Test
    void attachmentLimitsVersionConcurrencyAndDatabaseFailureDoNotLeakFiles() throws Exception {
        String id = draft(0L);
        var race = race(() -> {
            try { upload(id, 0, "race.png", PNG); return true; }
            catch (TravelFailure failure) { assertEquals(TravelFailure.Kind.CONFLICT, failure.kind()); return false; }
        });
        assertNotEquals(race.getFirst(), race.getLast());
        assertEquals(1L, count("application_attachment"));
        upload(id, 1, "second.png", PNG);
        conflict(() -> upload(id, 2, "third.png", PNG));
        String failed = draft(0L);
        jdbc.execute("ALTER TABLE application_attachment ADD CONSTRAINT ck_test_attachment CHECK (original_name<>'bad.png')");
        try {
            assertThrows(DataAccessException.class, () -> upload(failed, 0, "bad.png", PNG));
            assertEquals(0, travel.detail(session, "demo.employee", failed).version());
            try (var paths = Files.list(ROOT)) { assertEquals(2, paths.count()); }
        } finally {
            jdbc.execute("ALTER TABLE application_attachment DROP CHECK ck_test_attachment");
        }
        byte[] pdf = ("%PDF-1.4\n" + "a".repeat(100) + "\n%%EOF").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        attachments.upload(session, "demo.employee", failed, 0, "first.pdf", "application/pdf", pdf);
        conflict(() -> attachments.upload(session, "demo.employee", failed, 1, "second.pdf", "application/pdf", pdf));
    }

    @Test
    void deletionCleanupAndStorageRestartPreserveOnlyLiveFiles() throws Exception {
        String id = draft(0L);
        var first = upload(id, 0, "first.png", PNG);
        var second = upload(id, 1, "second.png", PNG);
        attachments.remove(session, "demo.employee", id, first.attachment().id(), 2);
        assertThrows(TravelFailure.class, () -> attachments.download(session, "demo.employee", first.attachment().id()));
        jdbc.update("UPDATE application_attachment SET created_at=UTC_TIMESTAMP(6)-INTERVAL 2 DAY");
        assertEquals(1, cleanup.clean());
        assertFalse(Files.exists(ROOT.resolve(first.attachment().id())));
        assertArrayEquals(PNG, new LocalPrivateFiles(ROOT.toString(), 128).read(second.attachment().id()));
        travel.delete(session, "demo.employee", id, 3);
        assertThrows(TravelFailure.class, () -> attachments.download(session, "demo.employee", second.attachment().id()));
        assertEquals(1, cleanup.clean());
        assertEquals(0L, count("application_attachment"));
    }

    @Test
    void concurrentUploadAndSubmitCannotChangeFrozenAttachments() throws Exception {
        String id = draft(0L);
        var index = new java.util.concurrent.atomic.AtomicInteger();
        var outcomes = race(() -> {
            try {
                if (index.incrementAndGet() == 1) {
                    upload(id, 0, "race.png", PNG);
                    return "upload";
                }
                submissions.submit(session, "demo.employee", id, 0, "submit-upload-race");
                return "submit";
            } catch (TravelFailure failure) {
                assertEquals(TravelFailure.Kind.CONFLICT, failure.kind());
                return "conflict";
            }
        });
        assertTrue(outcomes.contains("conflict"));
        assertEquals(1, outcomes.stream().filter(value -> !value.equals("conflict")).count());
        if (outcomes.contains("submit")) {
            assertEquals(0L, count("application_attachment"));
            assertTrue(submissions.snapshot(session, "demo.employee", id).businessJson().contains("\"attachments\":[]"));
        } else {
            assertEquals(1L, count("application_attachment"));
            assertEquals(0L, count("submission_snapshot"));
        }
    }

    @Test
    void httpEndpointsValidateUploadsIdempotencyAndDownloadHeaders() throws Exception {
        String id = draft(0L);
        String token = auth.login("demo.employee", PASSWORD).accessToken();
        var response = mvc.perform(multipart("/api/v1/applications/travel/" + id + "/attachments")
                .file(new MockMultipartFile("file", "proof.png", "image/png", PNG))
                .param("expectedVersion", "0").header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated()).andReturn();
        String fileId = json.readTree(response.getResponse().getContentAsString()).path("data").path("attachment").path("id").asText();
        mvc.perform(get("/api/v1/attachments/" + fileId + "/content").param("preview", "true")
                .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "sandbox; default-src 'none'"))
                .andExpect(content().bytes(PNG));
        mvc.perform(post("/api/v1/applications/travel/" + id + "/submit").header("Authorization", "Bearer " + token)
                .contentType("application/json").content("{\"expectedVersion\":1}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/applications/travel/" + id + "/submit").header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", "http-submit-key").contentType("application/json").content("{\"expectedVersion\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("IN_REVIEW"));
        mvc.perform(get("/api/v1/attachments/" + fileId + "/content"))
                .andExpect(status().isUnauthorized());
        Files.write(ROOT.resolve(fileId), new byte[] {1, 2, 3});
        assertThrows(StorageFailure.class, () -> attachments.download(session, "demo.employee", fileId));
    }

    private String draft(long budget) { return travel.create(session, "demo.employee", completeDraft(budget)).id(); }

    private TravelDraft completeDraft(long budget) {
        return new TravelDraft("客户拜访", "上海", "北京", LocalDateTime.of(2026, 12, 2, 9, 0),
                LocalDateTime.of(2026, 12, 3, 18, 0), "需求沟通", null, "高铁", budget, null);
    }

    private AttachmentService.Uploaded upload(String id, long version, String name, byte[] bytes) {
        return attachments.upload(session, "demo.employee", id, version, name, "image/png", bytes);
    }

    private String login(String username) {
        auth.login(username, PASSWORD);
        return jdbc.queryForObject("""
                SELECT s.session_id FROM login_session s JOIN user_account u ON u.id=s.user_id
                WHERE u.username=? ORDER BY s.expires_at DESC LIMIT 1
                """, String.class, username);
    }

    private long userId(String username) { return jdbc.queryForObject("SELECT id FROM user_account WHERE username=?", Long.class, username); }
    private long count(String table) { return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class); }

    private static void conflict(org.junit.jupiter.api.function.Executable operation) {
        assertEquals(TravelFailure.Kind.CONFLICT, assertThrows(TravelFailure.class, operation).kind());
    }

    private static <T> List<T> race(Callable<T> operation) throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var gate = new CountDownLatch(1);
            Callable<T> attempt = () -> { gate.await(); return operation.call(); };
            var first = pool.submit(attempt);
            var second = pool.submit(attempt);
            gate.countDown();
            return List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
        }
    }
}
