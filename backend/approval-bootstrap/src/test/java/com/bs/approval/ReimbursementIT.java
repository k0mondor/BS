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
class ReimbursementIT {
    static final String PASSWORD="Demo-test-password-123";
    static final Path ROOT=Path.of(System.getProperty("java.io.tmpdir"),"bs-reimbursement-it-"+UUID.randomUUID()).toAbsolutePath().normalize();
    @Container static final MySQLContainer MYSQL=new MySQLContainer(DockerImageName.parse(System.getProperty("test.mysql.image","mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
            .withDatabaseName("reimbursement_test").withUsername("reimbursement_test").withPassword("test-only-password");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",MYSQL::getJdbcUrl); r.add("spring.datasource.username",MYSQL::getUsername); r.add("spring.datasource.password",MYSQL::getPassword); r.add("approval.files.root",ROOT::toString);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired BusinessService business;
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
    @Test void independentReimbursementRequiresFinanceAndCompletesSharedWorkflow() {
        var draft=ReimbursementRulesTest.draft(null,List.of(ReimbursementRulesTest.expense(101,List.of(),true),
                ReimbursementRulesTest.expense(202,List.of(),true),ReimbursementRulesTest.expense(303,List.of(),true)));
        String id=business.create(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,draft).application().id();
        var submitted=submitReimbursement(id,0,"reimbursement-complete"); assertEquals(2,submitted.nodeCount());
        assertEquals(submitted,submitReimbursement(id,0,"reimbursement-complete"));
        var first=approve(manager,"manager",submitted.firstTaskId()); var result=approve(finance,"finance",first.nextTaskId());
        assertEquals("APPROVED",result.status());
        assertEquals(606,business.detail(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,id).application().totalCents());
        assertEquals(3,approvals.history(employee,"demo.employee",id,1,20).items().size());
        assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM business_outbox WHERE application_id=?",Integer.class,id));
        assertEquals(2,notifications.unreadCount(employee,"demo.employee"));
    }
    @Test void receiptBelongsToSameApplicationAndAdminCannotReadIt() {
        String id=reimbursement(null,100);
        var uploaded=attachments.upload(employee,"demo.employee",id,0,"receipt.pdf","application/pdf","%PDF-1.4\nreceipt\n%%EOF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        var draft=ReimbursementRulesTest.draft(null,List.of(ReimbursementRulesTest.expense(100,List.of(uploaded.attachment().id()),false)));
        business.update(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,id,1,draft);
        var submitted=submitReimbursement(id,2,"receipt-submit");
        assertNotNull(attachments.download(manager,"demo.manager",uploaded.attachment().id()));
        assertThrows(TravelFailure.class,()->attachments.download(admin,"demo.admin",uploaded.attachment().id()));
        String other=reimbursement(null,100);
        business.update(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,other,0,draft);
        assertThrows(TravelFailure.class,()->submitReimbursement(other,1,"foreign-receipt-submit"));
        assertEquals("DRAFT",business.detail(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,other).application().status());
        assertEquals("REIMBURSEMENT",approvals.task(manager,"demo.manager",submitted.firstTaskId()).applicationType());
    }
    @Test void approvedPurchaseCanBeLinkedButDraftOrOtherOwnerCannot() {
        String purchase=create(20000,30000);
        assertThrows(TravelFailure.class,()->reimbursement(purchase,100));
        var submitted=submit(purchase,0,"source-purchase-submit");
        var next=approve(manager,"manager",submitted.firstTaskId()); approve(finance,"finance",next.nextTaskId());
        String id=reimbursement(purchase,100);
        var result=submitReimbursement(id,0,"linked-reimbursement");
        assertTrue(business.snapshot(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,id).businessJson().contains(purchase));
        long original=jdbc.queryForObject("SELECT owner_id FROM approval_application WHERE id=?",Long.class,purchase);
        long other=jdbc.queryForObject("SELECT id FROM user_account WHERE username='demo.manager'",Long.class);
        jdbc.update("UPDATE approval_application SET owner_id=? WHERE id=?",other,purchase);
        try { assertThrows(TravelFailure.class,()->reimbursement(purchase,100)); }
        finally { jdbc.update("UPDATE approval_application SET owner_id=? WHERE id=?",original,purchase); }
        assertEquals(2,result.nodeCount());
    }
    @Test void rejectedReimbursementRetainsHistoryAndCancelsLaterTasks() {
        var submitted=submitReimbursement(reimbursement(null,1000000),0,"reject-reimbursement");
        assertEquals(3,submitted.nodeCount());
        var task=approvals.task(manager,"demo.manager",submitted.firstTaskId());
        var result=approvals.decide(manager,"demo.manager",task.id(),ApprovalStore.Action.REJECT,
                task.applicationVersion(),task.version(),"票据有误","reimbursement-reject");
        assertEquals("REJECTED",result.status());
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM approval_task WHERE application_id=? AND status='CANCELLED'",Integer.class,submitted.applicationId()));
        assertThrows(TravelFailure.class,()->submitReimbursement(submitted.applicationId(),2,"resubmit-terminal"));
    }
    @Test void approvedTravelCanBeLinkedAndSnapshotRetainsItsTripDetails() {
        var trip=new TravelDraft("关联差旅","杭州","上海",java.time.LocalDateTime.of(2026,12,2,9,0),
                java.time.LocalDateTime.of(2026,12,3,18,0),"客户拜访",null,"高铁",10000L,null);
        String source=travel.create(employee,"demo.employee",trip).id();
        var submitted=travelSubmissions.submit(employee,"demo.employee",source,0,"linked-travel-submit");
        approve(manager,"manager",submitted.firstTaskId());
        String id=reimbursement(source,100);
        submitReimbursement(id,0,"travel-reimbursement");
        String snapshot=business.snapshot(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,id).businessJson();
        assertTrue(snapshot.contains("关联差旅")); assertTrue(snapshot.contains("上海"));
    }
    @Test void concurrentSubmitAndWithdrawUseTheSameIdempotencyAndVersionFences() throws Exception {
        String id=reimbursement(null,100); var start=new CountDownLatch(1);
        WorkflowStore.Submitted submitted;
        try(var pool=Executors.newFixedThreadPool(10)) {
            var futures=new ArrayList<Future<WorkflowStore.Submitted>>();
            for(int i=0;i<10;i++) futures.add(pool.submit(()->{start.await(); return submitReimbursement(id,0,"reimbursement-concurrent");}));
            start.countDown(); submitted=futures.getFirst().get(20,TimeUnit.SECONDS);
            for(var future:futures) assertEquals(submitted,future.get(20,TimeUnit.SECONDS));
        }
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM approval_task WHERE application_id=?",Integer.class,id));
        var result=approvals.withdraw(employee,"demo.employee",id,1,"取消","withdraw-reimbursement");
        assertEquals("WITHDRAWN",result.status());
        assertEquals(result,approvals.withdraw(employee,"demo.employee",id,1,"取消","withdraw-reimbursement"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM approval_task WHERE application_id=? AND status IN ('WAITING','PENDING')",Integer.class,id));
        assertEquals(submitted,submitReimbursement(id,0,"reimbursement-concurrent"));
    }
    @Test void outboxFailureRollsBackReimbursementAndAllowsSameKeyRetry() {
        String id=reimbursement(null,100);
        jdbc.execute("ALTER TABLE business_outbox ADD CONSTRAINT test_reject_reimbursement CHECK(event_type<>'REIMBURSEMENT_SUBMITTED')");
        try { assertThrows(org.springframework.dao.DataAccessException.class,()->submitReimbursement(id,0,"rollback-reimbursement")); }
        finally { jdbc.execute("ALTER TABLE business_outbox DROP CHECK test_reject_reimbursement"); }
        assertEquals("DRAFT",business.detail(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,id).application().status());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM approval_task",Integer.class));
        assertDoesNotThrow(()->submitReimbursement(id,0,"rollback-reimbursement"));
    }
    @Test void httpRejectsFakeTotalAndExposesOnlyCalculatedAmount() throws Exception {
        String token=auth.login("demo.employee",PASSWORD).accessToken();
        var draft=ReimbursementRulesTest.draft(null,List.of(ReimbursementRulesTest.expense(111,List.of(),true)));
        var body=json.valueToTree(draft); ((com.fasterxml.jackson.databind.node.ObjectNode)body).put("totalCents",1);
        mvc.perform(post("/api/v1/applications/reimbursement").header("Authorization","Bearer "+token)
                .contentType("application/json").content(json.writeValueAsString(body)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.application.totalCents").value(111));
    }
}
