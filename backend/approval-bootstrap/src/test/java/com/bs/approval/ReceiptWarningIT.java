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
class ReceiptWarningIT {
    static final String PASSWORD="Demo-test-password-123";
    static final Path ROOT=Path.of(System.getProperty("java.io.tmpdir"),"bs-receipt-it-"+UUID.randomUUID()).toAbsolutePath().normalize();
    @Container static final MySQLContainer MYSQL=new MySQLContainer(DockerImageName.parse(System.getProperty("test.mysql.image","mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
            .withDatabaseName("receipt_test").withUsername("receipt_test").withPassword("test-only-password");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",MYSQL::getJdbcUrl); r.add("spring.datasource.username",MYSQL::getUsername); r.add("spring.datasource.password",MYSQL::getPassword); r.add("approval.files.root",ROOT::toString);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired BusinessService business;
    @Autowired com.bs.approval.application.business.ReceiptWarningService warnings;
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
    record Prepared(String id,long version) {}
    Prepared prepare(String session,String username,String number,String content) {
        var initial=ReimbursementRulesTest.draft(null,List.of(ReimbursementRulesTest.expense(100,List.of(),true)));
        String id=business.create(session,username,BusinessStore.Type.REIMBURSEMENT,initial).application().id();
        var uploaded=attachments.upload(session,username,id,0,"receipt.pdf","application/pdf",("%PDF-1.4\n"+content+"\n%%EOF").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        var expense=new ReimbursementDraft.Expense(UUID.randomUUID().toString(),"TRANSPORT",java.time.LocalDate.of(2026,12,1),"公务费用",100L,number,List.of(uploaded.attachment().id()),false,null);
        business.update(session,username,BusinessStore.Type.REIMBURSEMENT,id,1,ReimbursementRulesTest.draft(null,List.of(expense)));
        return new Prepared(id,2);
    }
    WorkflowStore.Submitted submit(Prepared prepared,String key) { return submitReimbursement(prepared.id(),prepared.version(),key); }
    @Test void sameContentAndNormalizedNumberProduceAuditableWarnings() {
        var first=prepare(employee,"demo.employee","INV-001","same-ticket"); submit(first,"first-receipt-submit");
        var second=prepare(employee,"demo.employee","inv 001","same-ticket");
        var result=submit(second,"second-receipt-submit");
        var report=warnings.warnings(employee,"demo.employee",second.id());
        assertEquals(2,report.count()); assertFalse(report.truncated());
        assertEquals(Set.of("NUMBER","CONTENT_SHA256"),report.warnings().stream().map(com.bs.approval.application.business.ReceiptWarningService.Warning::kind).collect(java.util.stream.Collectors.toSet()));
        assertTrue(report.warnings().stream().allMatch(w->first.id().equals(w.matchedApplicationId())));
        assertEquals(result,submit(second,"second-receipt-submit"));
        assertEquals(2,warnings.warnings(employee,"demo.employee",second.id()).count());
        assertTrue(business.snapshot(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,second.id()).businessJson().contains("\"receiptWarningCount\":2"));
    }
    @Test void withdrawnAndRejectedSourcesDoNotBlockLegitimateResubmission() {
        var first=prepare(employee,"demo.employee",null,"resubmitted-ticket"); var submitted=submit(first,"old-receipt-submit");
        approvals.withdraw(employee,"demo.employee",first.id(),submitted.version(),null,"withdraw-old-receipt");
        var second=prepare(employee,"demo.employee",null,"resubmitted-ticket"); submit(second,"replacement-receipt-submit");
        assertEquals(0,warnings.warnings(employee,"demo.employee",second.id()).count());
    }
    @Test void numberMatchWarnsEvenWhenImageBytesDiffer() {
        var first=prepare(employee,"demo.employee","INV-002","original-scan"); submit(first,"first-number-submit");
        var second=prepare(employee,"demo.employee","inv002","different-scan"); submit(second,"second-number-submit");
        var report=warnings.warnings(employee,"demo.employee",second.id());
        assertEquals(1,report.count()); assertEquals("NUMBER",report.warnings().getFirst().kind());
    }
    @Test void concurrentSubmissionsCannotBothMissTheSameFingerprint() throws Exception {
        var first=prepare(employee,"demo.employee",null,"concurrent-ticket");
        var second=prepare(employee,"demo.employee",null,"concurrent-ticket");
        var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->{start.await(); return submit(first,"concurrent-receipt-one");});
            var b=pool.submit(()->{start.await(); return submit(second,"concurrent-receipt-two");});
            start.countDown(); a.get(20,TimeUnit.SECONDS); b.get(20,TimeUnit.SECONDS);
        }
        assertEquals(1,warnings.warnings(employee,"demo.employee",first.id()).count()+warnings.warnings(employee,"demo.employee",second.id()).count());
    }
    @Test void otherOwnersMatchedIdsAreRedactedAndAdminCannotReadWarnings() {
        var first=prepare(employee,"demo.employee",null,"shared-ticket"); submit(first,"owner-one-submit");
        jdbc.update("""
                INSERT INTO user_account(username,email_normalized,display_name,password_hash,department_id,status)
                SELECT 'receipt.other','receipt.other@example.test','另一员工',password_hash,department_id,'ACTIVE' FROM user_account WHERE username='demo.employee'
                """);
        long user=jdbc.queryForObject("SELECT id FROM user_account WHERE username='receipt.other'",Long.class);
        jdbc.update("INSERT INTO user_role SELECT ?,id FROM `role` WHERE role_code='EMPLOYEE'",user);
        auth.login("receipt.other",PASSWORD);
        String session=jdbc.queryForObject("SELECT session_id FROM login_session WHERE user_id=?",String.class,user);
        var second=prepare(session,"receipt.other",null,"shared-ticket");
        business.submit(session,"receipt.other",BusinessStore.Type.REIMBURSEMENT,second.id(),2,"other-owner-submit");
        var report=warnings.warnings(session,"receipt.other",second.id());
        assertEquals(1,report.count()); assertNull(report.warnings().getFirst().matchedApplicationId());
        assertThrows(TravelFailure.class,()->warnings.warnings(admin,"demo.admin",second.id()));
        assertNotNull(warnings.warnings(manager,"demo.manager",second.id()));
    }
    @Test void submissionFailureRollsBackWarningsAndFingerprints() {
        var first=prepare(employee,"demo.employee",null,"rollback-ticket"); submit(first,"rollback-source-submit");
        var second=prepare(employee,"demo.employee",null,"rollback-ticket");
        jdbc.execute("ALTER TABLE business_outbox ADD CONSTRAINT test_receipt_rollback CHECK(event_type<>'REIMBURSEMENT_SUBMITTED' OR application_id<>'"+second.id()+"')");
        try { assertThrows(org.springframework.dao.DataAccessException.class,()->submit(second,"rollback-receipt-key")); }
        finally { jdbc.execute("ALTER TABLE business_outbox DROP CHECK test_receipt_rollback"); }
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM receipt_warning WHERE application_id=?",Integer.class,second.id()));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM receipt_fingerprint WHERE application_id=?",Integer.class,second.id()));
        assertDoesNotThrow(()->submit(second,"rollback-receipt-key"));
    }
}
