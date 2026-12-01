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
class PurchaseIT {
    static final String PASSWORD="Demo-test-password-123";
    static final Path ROOT=Path.of(System.getProperty("java.io.tmpdir"),"bs-purchase-it-"+UUID.randomUUID()).toAbsolutePath().normalize();
    @Container static final MySQLContainer MYSQL=new MySQLContainer(DockerImageName.parse(System.getProperty("test.mysql.image","mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
            .withDatabaseName("purchase_test").withUsername("purchase_test").withPassword("test-only-password");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",MYSQL::getJdbcUrl); r.add("spring.datasource.username",MYSQL::getUsername); r.add("spring.datasource.password",MYSQL::getPassword); r.add("approval.files.root",ROOT::toString);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired BusinessService business;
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
    @Test void purchaseCompletesSharedApprovalHistoryNotificationsAndOutbox() {
        String id=create(20000,30000); var submitted=submit(id,0,"purchase-complete");
        assertEquals(2,submitted.nodeCount());
        assertEquals("PURCHASE",approvals.task(manager,"demo.manager",submitted.firstTaskId()).applicationType());
        var first=approve(manager,"manager",submitted.firstTaskId()); var last=approve(finance,"finance",first.nextTaskId());
        assertEquals("APPROVED",last.status());
        assertEquals(3,approvals.history(employee,"demo.employee",id,1,20).items().size());
        assertEquals(2,notifications.unreadCount(employee,"demo.employee"));
        assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM business_outbox WHERE application_id=?",Integer.class,id));
        assertTrue(business.snapshot(employee,"demo.employee",BusinessStore.Type.PURCHASE,id).businessJson().contains("lineAmountsCents"));
        assertThrows(TravelFailure.class,()->business.update(employee,"demo.employee",BusinessStore.Type.PURCHASE,id,last.applicationVersion(),PurchaseRulesTest.draft(20000,30000)));
    }
    @Test void thresholdAndOverBudgetBothIncludeLeaderOnlyOnce() {
        for(long[] amounts:List.of(new long[]{1000000,2000000},new long[]{20000,10000},new long[]{1000000,10000})) {
            var submitted=submit(create(amounts[0],amounts[1]),0,"route-"+UUID.randomUUID()); assertEquals(3,submitted.nodeCount());
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM approval_task WHERE application_id=? AND role_code='COMPANY_LEADER'",Integer.class,submitted.applicationId()));
        }
    }
    @Test void attachmentAndDraftShareVersionAndSubmissionReplayIsStable() {
        String id=create(20000,30000);
        var upload=attachments.upload(employee,"demo.employee",id,0,"quote.pdf","application/pdf","%PDF-1.4\nquote\n%%EOF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        assertThrows(TravelFailure.class,()->submit(id,0,"stale-submit-key"));
        var result=submit(id,upload.version(),"stable-submit-key"); assertEquals(result,submit(id,upload.version(),"stable-submit-key"));
        assertThrows(TravelFailure.class,()->submit(id,upload.version()+1,"stable-submit-key"));
        assertNotNull(attachments.download(manager,"demo.manager",upload.attachment().id()));
        assertThrows(TravelFailure.class,()->attachments.download(admin,"demo.admin",upload.attachment().id()));
    }
    @Test void concurrentSameKeyCreatesOneWorkflow() throws Exception {
        String id=create(20000,30000); var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(10)) {
            var futures=new ArrayList<Future<WorkflowStore.Submitted>>();
            for(int i=0;i<10;i++) futures.add(pool.submit(()->{start.await(); return submit(id,0,"concurrent-submit");}));
            start.countDown(); var first=futures.getFirst().get(20,TimeUnit.SECONDS);
            for(var future:futures) assertEquals(first,future.get(20,TimeUnit.SECONDS));
        }
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM approval_task WHERE application_id=?",Integer.class,id));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM submission_snapshot WHERE application_id=?",Integer.class,id));
    }
    @Test void rollbackRestoresDraftAndReleasesIdempotencyKey() {
        String id=create(20000,30000);
        jdbc.execute("ALTER TABLE business_outbox ADD CONSTRAINT test_reject_purchase CHECK(event_type<>'PURCHASE_SUBMITTED')");
        try { assertThrows(org.springframework.dao.DataAccessException.class,()->submit(id,0,"rollback-submit")); }
        finally { jdbc.execute("ALTER TABLE business_outbox DROP CHECK test_reject_purchase"); }
        assertEquals("DRAFT",business.detail(employee,"demo.employee",BusinessStore.Type.PURCHASE,id).application().status());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM approval_task",Integer.class));
        assertDoesNotThrow(()->submit(id,0,"rollback-submit"));
    }
    @Test void approveAndWithdrawRaceHasOneEffectiveTransition() throws Exception {
        String id=create(20000,30000); var submitted=submit(id,0,"race-submit"); var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var actions=List.<Callable<Boolean>>of(()->{start.await(); try { approve(manager,"manager",submitted.firstTaskId()); return true; } catch(TravelFailure conflict) { return false; }},
                    ()->{start.await(); try { approvals.withdraw(employee,"demo.employee",id,1,null,"race-withdraw"); return true; } catch(TravelFailure conflict) { return false; }});
            var a=pool.submit(actions.get(0)); var b=pool.submit(actions.get(1)); start.countDown();
            assertEquals(1,(a.get(20,TimeUnit.SECONDS)?1:0)+(b.get(20,TimeUnit.SECONDS)?1:0));
        }
        assertEquals(2,approvals.history(employee,"demo.employee",id,1,20).items().size());
    }
    @Test void httpUsesServerCalculatedAmountsAndRejectsUnauthorizedAccess() throws Exception {
        String token=auth.login("demo.employee",PASSWORD).accessToken();
        String body=json.writeValueAsString(PurchaseRulesTest.draft(20000,30000));
        mvc.perform(post("/api/v1/applications/purchase").header("Authorization","Bearer "+token).contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.application.totalCents").value(20000));
        mvc.perform(get("/api/v1/applications/purchase")).andExpect(status().isUnauthorized());
        String id=create(20000,30000);
        assertThrows(TravelFailure.class,()->business.detail(admin,"demo.admin",BusinessStore.Type.PURCHASE,id));
        assertThrows(TravelFailure.class,()->business.detail(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,id));
    }
}
