package com.bs.approval;

import com.bs.approval.application.business.BusinessService;
import com.bs.approval.application.identity.AuthService;
import com.bs.approval.application.travel.*;
import com.bs.approval.domain.business.*;
import com.bs.approval.domain.travel.*;
import com.bs.approval.infrastructure.identity.LocalDemoDataInitializer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"approval.reminders.enabled=false","approval.demo.enabled=false","approval.files.cleanup-enabled=false",
        "approval.auth.secret=YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXowMTIzNDU2Nzg="})
@ActiveProfiles({"mysql","local"}) @Testcontainers @AutoConfigureMockMvc
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class CopyIT {
    static final String PASSWORD="Demo-test-password-123";
    static final Path ROOT=Path.of(System.getProperty("java.io.tmpdir"),"bs-copy-it-"+UUID.randomUUID()).toAbsolutePath().normalize();
    @Container static final MySQLContainer MYSQL=new MySQLContainer(DockerImageName.parse(System.getProperty("test.mysql.image","mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
            .withDatabaseName("copy_test").withUsername("copy_test").withPassword("test-only-password");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",MYSQL::getJdbcUrl); r.add("spring.datasource.username",MYSQL::getUsername); r.add("spring.datasource.password",MYSQL::getPassword); r.add("approval.files.root",ROOT::toString);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired BusinessService business;
    @Autowired com.bs.approval.application.business.CopyService copies;
    @Autowired TravelService travel;
    @Autowired SubmissionService travelSubmissions;
    @Autowired AuthService auth;
    @Autowired ApprovalService approvals;
    @Autowired AttachmentService attachments;
    @Autowired NotificationService notifications;
    @Autowired LocalDemoDataInitializer initializer;
    @Autowired MockMvc mvc;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    String employee,manager,finance,leader,admin;
    @BeforeEach void reset() {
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
        jdbc.update("DELETE FROM application_copy_request");
        jdbc.update("UPDATE approval_application SET original_application_id=NULL");
        for(String table:List.of("approval_operation","submission_idempotency","user_notification","business_outbox","approval_history","approval_task","submission_snapshot","application_attachment","business_document","approval_application","department_confirmation_audit","login_session","travel_approver_substitute")) jdbc.update("DELETE FROM "+table);
        jdbc.update("UPDATE travel_rule_version SET finance_user_id=NULL,leader_user_id=NULL");
        jdbc.update("UPDATE department SET manager_user_id=NULL,status='ACTIVE'"); jdbc.update("DELETE FROM user_role"); jdbc.update("DELETE FROM user_account");
        initializer.initialize(PASSWORD);
        employee=login("employee"); manager=login("manager"); finance=login("finance"); leader=login("leader"); admin=login("admin");
    }
    @AfterAll static void cleanup() throws Exception {
        assertTrue(ROOT.startsWith(Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize()));
        try(var files=Files.list(ROOT)) { for(var file:files.toList()) { assertTrue(file.getFileName().toString().matches("[0-9a-f-]{36}")); Files.delete(file); } }
        Files.delete(ROOT);
    }
    String login(String name) {
        auth.login("demo."+name,PASSWORD);
        return jdbc.queryForObject("SELECT session_id FROM login_session s JOIN user_account u ON u.id=s.user_id WHERE username=?",String.class,"demo."+name);
    }
    String create(long total,long budget) { return business.create(employee,"demo.employee",BusinessStore.Type.PURCHASE,PurchaseRulesTest.draft(total,budget)).application().id(); }
    WorkflowStore.Submitted submit(String id,long version,String key) { return business.submit(employee,"demo.employee",BusinessStore.Type.PURCHASE,id,version,key); }
    ApprovalStore.Result approve(String session,String user,String taskId) {
        var task=approvals.task(session,"demo."+user,taskId);
        return approvals.decide(session,"demo."+user,taskId,ApprovalStore.Action.APPROVE,task.applicationVersion(),task.version(),"同意","approve-"+UUID.randomUUID());
    }
    String reimbursement(String source,long amount) {
        return business.create(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,
                ReimbursementRulesTest.draft(source,List.of(ReimbursementRulesTest.expense(amount,List.of(),true)))).application().id();
    }
    WorkflowStore.Submitted submitReimbursement(String id,long version,String key) {
        return business.submit(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,id,version,key);
    }
    record Ended(String id, long version) {}
    Ended ended(String type, boolean reject) {
        WorkflowStore.Submitted submitted;
        if (type.equals("TRAVEL")) {
            var draft = new TravelDraft("复制差旅", "杭州", "上海", java.time.LocalDateTime.of(2026,12,3,9,0),
                    java.time.LocalDateTime.of(2026,12,4,18,0), "拜访客户", null, "高铁", 10000L, null);
            String id = travel.create(employee,"demo.employee",draft).id();
            submitted = travelSubmissions.submit(employee,"demo.employee",id,0,"submit-"+UUID.randomUUID());
        } else if (type.equals("PURCHASE")) submitted = submit(create(20000,30000),0,"submit-"+UUID.randomUUID());
        else submitted = submitReimbursement(reimbursement(null,100),0,"submit-"+UUID.randomUUID());
        ApprovalStore.Result result;
        if (reject) {
            var task = approvals.task(manager,"demo.manager",submitted.firstTaskId());
            result = approvals.decide(manager,"demo.manager",task.id(),ApprovalStore.Action.REJECT,
                    task.applicationVersion(),task.version(),"补充材料","reject-"+UUID.randomUUID());
        } else result = approvals.withdraw(employee,"demo.employee",submitted.applicationId(),1,null,"withdraw-"+UUID.randomUUID());
        return new Ended(submitted.applicationId(),result.applicationVersion());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"TRAVEL,true","TRAVEL,false","PURCHASE,true","PURCHASE,false","REIMBURSEMENT,true","REIMBURSEMENT,false"})
    void threeTypesCopyTerminalRecordsAndResubmitAsNewWorkflow(String type, boolean rejected) {
        var source = ended(type,rejected);
        String snapshot = jdbc.queryForObject("SELECT business_json FROM submission_snapshot WHERE application_id=?",String.class,source.id());
        var originalHistory = approvals.history(employee,"demo.employee",source.id(),1,20).items();
        long notificationsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM user_notification",Long.class);
        var copied = copies.copy(employee,"demo.employee",source.id(),source.version(),"copy-request-key");
        assertNotEquals(source.id(),copied.applicationId());
        assertEquals("DRAFT",copied.status()); assertEquals(0,copied.version());
        assertEquals(copied,copies.copy(employee,"demo.employee",source.id(),source.version(),"copy-request-key"));
        assertEquals(source.id(),jdbc.queryForObject("SELECT original_application_id FROM approval_application WHERE id=?",String.class,copied.applicationId()));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM approval_task WHERE application_id=?",Integer.class,copied.applicationId()));
        assertEquals(notificationsBefore,jdbc.queryForObject("SELECT COUNT(*) FROM user_notification",Long.class));
        assertEquals(originalHistory,approvals.history(employee,"demo.employee",source.id(),1,20).items());
        assertEquals(snapshot,jdbc.queryForObject("SELECT business_json FROM submission_snapshot WHERE application_id=?",String.class,source.id()));
        WorkflowStore.Submitted resubmitted;
        if(type.equals("TRAVEL")) {
            assertEquals(source.id(),travel.detail(employee,"demo.employee",copied.applicationId()).originalApplicationId());
            resubmitted=travelSubmissions.submit(employee,"demo.employee",copied.applicationId(),0,"resubmit-key");
        } else {
            var kind=BusinessStore.Type.valueOf(type);
            assertEquals(source.id(),business.detail(employee,"demo.employee",kind,copied.applicationId()).application().originalApplicationId());
            resubmitted=business.submit(employee,"demo.employee",kind,copied.applicationId(),0,"resubmit-key");
        }
        assertEquals("IN_REVIEW",resubmitted.status());
        assertEquals(copied,copies.copy(employee,"demo.employee",source.id(),source.version(),"copy-request-key"));
        assertTrue(jdbc.queryForObject("SELECT business_json FROM submission_snapshot WHERE application_id=?",String.class,copied.applicationId()).contains(source.id()));
    }
    @Test void onlyOwnerCanCopyAndOnlyRejectedWithdrawnAreEligible() {
        String draft=create(20000,30000);
        assertThrows(TravelFailure.class,()->copies.copy(employee,"demo.employee",draft,0,"copy-draft-key"));
        var submitted=submit(draft,0,"submit-purchase");
        assertThrows(TravelFailure.class,()->copies.copy(employee,"demo.employee",draft,1,"copy-review-key"));
        var next=approve(manager,"manager",submitted.firstTaskId()); var finalResult=approve(finance,"finance",next.nextTaskId());
        assertThrows(TravelFailure.class,()->copies.copy(employee,"demo.employee",draft,finalResult.applicationVersion(),"copy-approved-key"));
        var source=ended("PURCHASE",true);
        assertEquals(TravelFailure.Kind.NOT_FOUND,assertThrows(TravelFailure.class,()->copies.copy(manager,"demo.manager",source.id(),source.version(),"copy-other-user")).kind());
        assertThrows(TravelFailure.class,()->copies.copy(admin,"demo.admin",source.id(),source.version(),"copy-admin-key"));
        assertThrows(TravelFailure.class,()->copies.copy(employee,"demo.employee",source.id(),source.version()-1,"copy-stale-key"));
    }
    @Test void concurrentSameKeyCreatesExactlyOneDraftAndChangedPayloadConflicts() throws Exception {
        var source=ended("PURCHASE",true); var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(10)) {
            var futures=new ArrayList<Future<CopyStore.Result>>();
            for(int i=0;i<10;i++) futures.add(pool.submit(()->{start.await(); return copies.copy(employee,"demo.employee",source.id(),source.version(),"concurrent-copy");}));
            start.countDown(); var first=futures.getFirst().get(20,TimeUnit.SECONDS);
            for(var future:futures) assertEquals(first,future.get(20,TimeUnit.SECONDS));
        }
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM approval_application WHERE original_application_id=?",Integer.class,source.id()));
        assertThrows(TravelFailure.class,()->copies.copy(employee,"demo.employee",source.id(),source.version()+1,"concurrent-copy"));
    }
    @Test void deletingCopiedDraftDoesNotCauseReplayToCreateAnotherOne() {
        var source=ended("PURCHASE",false);
        var copied=copies.copy(employee,"demo.employee",source.id(),source.version(),"copy-delete-key");
        business.delete(employee,"demo.employee",BusinessStore.Type.PURCHASE,copied.applicationId(),0);
        assertEquals(copied,copies.copy(employee,"demo.employee",source.id(),source.version(),"copy-delete-key"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM approval_application WHERE original_application_id=?",Integer.class,source.id()));
    }
    @Test void resubmissionUsesNewRuleVersionWithoutRewritingOriginalSnapshot() {
        var source=ended("TRAVEL",true);
        String frozen=jdbc.queryForObject("SELECT route_json FROM submission_snapshot WHERE application_id=?",String.class,source.id());
        long previous=jdbc.queryForObject("SELECT version_id FROM current_travel_rule WHERE id=1",Long.class);
        jdbc.update("""
                INSERT INTO travel_rule_version(threshold_cents,finance_user_id,leader_user_id)
                SELECT 0,finance_user_id,leader_user_id FROM travel_rule_version WHERE id=?
                """,previous);
        long next=jdbc.queryForObject("SELECT MAX(id) FROM travel_rule_version",Long.class);
        jdbc.update("UPDATE current_travel_rule SET version_id=? WHERE id=1",next);
        try {
            var copied=copies.copy(employee,"demo.employee",source.id(),source.version(),"copy-new-rule");
            var submitted=travelSubmissions.submit(employee,"demo.employee",copied.applicationId(),0,"submit-new-rule");
            assertEquals(3,submitted.nodeCount());
            assertEquals(Long.toString(next),travelSubmissions.snapshot(employee,"demo.employee",copied.applicationId()).ruleVersion());
            assertEquals(frozen,jdbc.queryForObject("SELECT route_json FROM submission_snapshot WHERE application_id=?",String.class,source.id()));
        } finally { jdbc.update("UPDATE current_travel_rule SET version_id=? WHERE id=1",previous); }
    }
    @Test void failureRollsBackNewDraftAndCopyRequestThenSameKeyCanRetry() {
        var source=ended("PURCHASE",true);
        jdbc.execute("ALTER TABLE approval_application ADD CONSTRAINT test_no_copy CHECK(original_application_id IS NULL)");
        try { assertThrows(org.springframework.dao.DataAccessException.class,()->copies.copy(employee,"demo.employee",source.id(),source.version(),"rollback-copy-key")); }
        finally { jdbc.execute("ALTER TABLE approval_application DROP CHECK test_no_copy"); }
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM application_copy_request",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM approval_application",Integer.class));
        assertDoesNotThrow(()->copies.copy(employee,"demo.employee",source.id(),source.version(),"rollback-copy-key"));
    }
    @Test void receiptReferencesAreClearedAndOriginalFilesStayReadable() {
        String id=reimbursement(null,100);
        var uploaded=attachments.upload(employee,"demo.employee",id,0,"receipt.pdf","application/pdf","%PDF-1.4\nreceipt\n%%EOF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        var draft=ReimbursementRulesTest.draft(null,List.of(ReimbursementRulesTest.expense(100,List.of(uploaded.attachment().id()),false)));
        business.update(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,id,1,draft);
        submitReimbursement(id,2,"submit-receipt");
        var withdrawn=approvals.withdraw(employee,"demo.employee",id,3,null,"withdraw-receipt");
        var copied=copies.copy(employee,"demo.employee",id,withdrawn.applicationVersion(),"copy-receipt-key");
        var copiedDraft=(ReimbursementDraft)business.detail(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,copied.applicationId()).draft();
        assertTrue(copiedDraft.expenses().getFirst().attachmentIds().isEmpty());
        assertFalse(copiedDraft.expenses().getFirst().withoutReceipt());
        assertTrue(attachments.list(employee,"demo.employee",copied.applicationId()).isEmpty());
        assertNotNull(attachments.download(employee,"demo.employee",uploaded.attachment().id()));
        assertThrows(TravelFailure.class,()->submitReimbursement(copied.applicationId(),0,"resubmit-missing-receipt"));
    }
    @Test void onlinePurchaseRequiresNewScreenshotAfterCopy() {
        String id=create(20000,30000);
        byte[] jpeg={(byte)255,(byte)216,(byte)255,0,(byte)255,(byte)217};
        var uploaded=attachments.upload(employee,"demo.employee",id,0,"quote.jpg","image/jpeg",jpeg);
        var original=PurchaseRulesTest.draft(20000,30000);
        var first=original.quotes().getFirst();
        var online=new PurchaseDraft.Quote(first.id(),first.supplier(),first.quotedOn(),first.amountCents(),null,
                true,"https://example.org/product",List.of(uploaded.attachment().id()));
        var draft=new PurchaseDraft(original.title(),original.reason(),original.expectedArrival(),original.project(),original.budgetLimitCents(),null,
                original.lines(),List.of(online,original.quotes().getLast()),online.id(),original.selectionReason(),null,null);
        business.update(employee,"demo.employee",BusinessStore.Type.PURCHASE,id,1,draft);
        submit(id,2,"online-purchase-submit");
        var withdrawn=approvals.withdraw(employee,"demo.employee",id,3,null,"online-purchase-withdraw");
        var copied=copies.copy(employee,"demo.employee",id,withdrawn.applicationVersion(),"copy-online-purchase");
        var copiedDraft=(PurchaseDraft)business.detail(employee,"demo.employee",BusinessStore.Type.PURCHASE,copied.applicationId()).draft();
        assertTrue(copiedDraft.quotes().getFirst().attachmentIds().isEmpty());
        assertTrue(copiedDraft.quotes().getFirst().online());
        assertThrows(TravelFailure.class,()->submit(copied.applicationId(),0,"new-screenshot-required"));
    }
    @Test void httpRequiresAuthenticationVersionAndIdempotencyKey() throws Exception {
        var source=ended("TRAVEL",true);
        mvc.perform(post("/api/v1/applications/"+source.id()+"/copy")).andExpect(status().isForbidden());
        String token=auth.login("demo.employee",PASSWORD).accessToken();
        mvc.perform(post("/api/v1/applications/"+source.id()+"/copy").header("Authorization","Bearer "+token)
                .contentType("application/json").content("{\"expectedVersion\":"+source.version()+"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/applications/"+source.id()+"/copy").header("Authorization","Bearer "+token)
                .header("Idempotency-Key","missing-version-key").contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/applications/"+source.id()+"/copy").header("Authorization","Bearer "+token)
                .header("Idempotency-Key","http-copy-key").contentType("application/json").content("{\"expectedVersion\":"+source.version()+"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.originalApplicationId").value(source.id()))
                .andExpect(jsonPath("$.data.status").value("DRAFT"));
    }
}
