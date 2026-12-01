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
class DelegationIT {
    static final String PASSWORD="Demo-test-password-123";
    static final Path ROOT=Path.of(System.getProperty("java.io.tmpdir"),"bs-delegation-it-"+UUID.randomUUID()).toAbsolutePath().normalize();
    @Container static final MySQLContainer MYSQL=new MySQLContainer(DockerImageName.parse(System.getProperty("test.mysql.image","mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
            .withDatabaseName("delegation_test").withUsername("delegation_test").withPassword("test-only-password");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",MYSQL::getJdbcUrl); r.add("spring.datasource.username",MYSQL::getUsername); r.add("spring.datasource.password",MYSQL::getPassword); r.add("approval.files.root",ROOT::toString);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired BusinessService business;
    @Autowired FixedPolicyService policies;
    @Autowired DelegationService delegations;
    @Autowired ReminderService reminders;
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
    long extraUser() {
        jdbc.update("""
                INSERT INTO user_account(username,email_normalized,display_name,password_hash,department_id,status)
                SELECT 'group.reviewer','group.reviewer@example.test','会签成员',password_hash,department_id,'ACTIVE'
                FROM user_account WHERE username='demo.manager'
                """);
        long id=jdbc.queryForObject("SELECT id FROM user_account WHERE username='group.reviewer'",Long.class);
        jdbc.update("INSERT INTO user_role SELECT ?,id FROM `role` WHERE role_code IN ('EMPLOYEE','DEPARTMENT_MANAGER')",id);
        return id;
    }
    String extraSession() {
        auth.login("group.reviewer",PASSWORD);
        return jdbc.queryForObject("SELECT session_id FROM login_session s JOIN user_account u ON u.id=s.user_id WHERE u.username='group.reviewer'",String.class);
    }
    void configure(String mode,long person) {
        var current=policies.current(admin,"demo.admin");
        policies.publish(admin,"demo.admin",current.version(),List.of(new FixedPolicyStore.Group("DEPARTMENT_MANAGER",mode,List.of(person))),"启用多人审批");
    }
    ApprovalStore.Result decide(String session,String username,String taskId,ApprovalStore.Action action,String key) {
        var task=approvals.task(session,username,taskId);
        return approvals.decide(session,username,taskId,action,task.applicationVersion(),task.version(),action==ApprovalStore.Action.REJECT?"不同意":"同意",key);
    }
    @Test void singleTaskDelegatesWithAuditAndReplayButOriginalCannotApprove() {
        long extra=extraUser(); String other=extraSession();
        var submitted=submit(create(20000,30000),0,"delegate-submit");
        var result=delegations.delegate(manager,"demo.manager",submitted.firstTaskId(),1,0,extra,"休假交接","delegate-key");
        assertEquals(result,delegations.delegate(manager,"demo.manager",submitted.firstTaskId(),1,0,extra,"休假交接","delegate-key"));
        assertThrows(TravelFailure.class,()->delegations.delegate(manager,"demo.manager",submitted.firstTaskId(),1,0,extra,"不同原因","delegate-key"));
        assertThrows(TravelFailure.class,()->decide(manager,"demo.manager",submitted.firstTaskId(),ApprovalStore.Action.APPROVE,"former-cannot-approve"));
        assertEquals(1,delegations.history(manager,"demo.manager",submitted.firstTaskId()).size());
        assertNotNull(business.detail(manager,"demo.manager",BusinessStore.Type.PURCHASE,submitted.applicationId()));
        var approved=decide(other,"group.reviewer",submitted.firstTaskId(),ApprovalStore.Action.APPROVE,"delegate-approve");
        assertNotNull(approved.nextTaskId());
        assertEquals(List.of("SUBMITTED","DELEGATE","APPROVE"),approvals.history(employee,"demo.employee",submitted.applicationId(),1,20).items().stream().map(ApprovalStore.History::action).toList());
    }
    @Test void delegationRejectsSelfApplicantWrongRoleAndCycles() {
        long extra=extraUser(); String other=extraSession();
        var submitted=submit(create(20000,30000),0,"invalid-delegate-submit");
        long owner=jdbc.queryForObject("SELECT id FROM user_account WHERE username='demo.employee'",Long.class);
        jdbc.update("INSERT INTO user_role SELECT ?,id FROM `role` WHERE role_code='DEPARTMENT_MANAGER'",owner);
        long financeId=jdbc.queryForObject("SELECT id FROM user_account WHERE username='demo.finance'",Long.class);
        assertThrows(TravelFailure.class,()->delegations.delegate(manager,"demo.manager",submitted.firstTaskId(),1,0,owner,"不能自审","owner-delegate-key"));
        assertThrows(TravelFailure.class,()->delegations.delegate(manager,"demo.manager",submitted.firstTaskId(),1,0,financeId,"错误岗位","wrong-role-key"));
        var result=delegations.delegate(manager,"demo.manager",submitted.firstTaskId(),1,0,extra,"交接","first-transfer-key");
        long original=jdbc.queryForObject("SELECT id FROM user_account WHERE username='demo.manager'",Long.class);
        assertThrows(TravelFailure.class,()->delegations.delegate(other,"group.reviewer",submitted.firstTaskId(),result.applicationVersion(),result.taskVersion(),original,"循环","cycle-transfer-key"));
        assertThrows(TravelFailure.class,()->delegations.delegate(other,"group.reviewer",submitted.firstTaskId(),1,0,original,"旧版本","stale-transfer-key"));
    }
    @Test void groupMemberDelegationKeepsAllModeCompletionCorrect() {
        long extra=extraUser(); configure("ALL",extra); String other=extraSession();
        jdbc.update("""
                INSERT INTO user_account(username,email_normalized,display_name,password_hash,department_id,status)
                SELECT 'delegate.third','delegate.third@example.test','受托成员',password_hash,department_id,'ACTIVE' FROM user_account WHERE username='demo.manager'
                """);
        long third=jdbc.queryForObject("SELECT id FROM user_account WHERE username='delegate.third'",Long.class);
        jdbc.update("INSERT INTO user_role SELECT ?,id FROM `role` WHERE role_code IN ('EMPLOYEE','DEPARTMENT_MANAGER')",third);
        auth.login("delegate.third",PASSWORD);
        String thirdSession=jdbc.queryForObject("SELECT session_id FROM login_session s JOIN user_account u ON u.id=s.user_id WHERE u.username='delegate.third'",String.class);
        var submitted=submit(create(20000,30000),0,"group-delegate-submit");
        delegations.delegate(manager,"demo.manager",submitted.firstTaskId(),1,0,third,"换班","group-delegate-key");
        assertNull(decide(other,"group.reviewer",submitted.firstTaskId(),ApprovalStore.Action.APPROVE,"group-member-vote").nextTaskId());
        assertNotNull(decide(thirdSession,"delegate.third",submitted.firstTaskId(),ApprovalStore.Action.APPROVE,"delegated-member-vote").nextTaskId());
        assertEquals(1,policies.votes(thirdSession,"delegate.third",submitted.firstTaskId()).stream().filter(v->v.status().equals("CANCELLED")).count());
    }
    @Test void remindersAreDurableDeduplicatedAndStopAfterDecision() {
        var submitted=submit(create(20000,30000),0,"reminder-submit");
        jdbc.update("UPDATE approval_task SET activated_at=UTC_TIMESTAMP(6)-INTERVAL 25 HOUR WHERE id=?",submitted.firstTaskId());
        assertEquals(1,reminders.scan()); assertEquals(0,reminders.scan());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM user_notification WHERE event_type='TASK_OVERDUE'",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM business_outbox WHERE event_type='TASK_OVERDUE'",Integer.class));
        jdbc.update("UPDATE approval_task SET activated_at=UTC_TIMESTAMP(6)-INTERVAL 49 HOUR WHERE id=?",submitted.firstTaskId());
        assertEquals(1,reminders.scan());
        approve(manager,"manager",submitted.firstTaskId());
        assertEquals(0,reminders.scan());
    }
    @Test void concurrentReminderScansCreateOneDeliveryPerRecipientAndRound() throws Exception {
        var submitted=submit(create(20000,30000),0,"concurrent-reminder-submit");
        jdbc.update("UPDATE approval_task SET activated_at=UTC_TIMESTAMP(6)-INTERVAL 25 HOUR WHERE id=?",submitted.firstTaskId());
        try(var pool=Executors.newFixedThreadPool(5)) {
            var futures=new ArrayList<Future<Integer>>();
            for(int i=0;i<5;i++) futures.add(pool.submit(reminders::scan));
            int count=0; for(var future:futures) count+=future.get(20,TimeUnit.SECONDS);
            assertEquals(1,count);
        }
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM task_reminder",Integer.class));
    }
    @Test void groupRemindersOnlyTargetMembersStillAwaitingTheirVote() {
        long extra=extraUser(); configure("ALL",extra);
        var submitted=submit(create(20000,30000),0,"group-reminder-submit");
        decide(manager,"demo.manager",submitted.firstTaskId(),ApprovalStore.Action.APPROVE,"group-first-vote");
        jdbc.update("UPDATE approval_task SET activated_at=UTC_TIMESTAMP(6)-INTERVAL 25 HOUR WHERE id=?",submitted.firstTaskId());
        assertEquals(1,reminders.scan()); assertEquals(0,reminders.scan());
        assertEquals(extra,jdbc.queryForObject("SELECT recipient_id FROM task_reminder",Long.class));
        approvals.withdraw(employee,"demo.employee",submitted.applicationId(),2,null,"stop-group-reminder");
        assertEquals(0,reminders.scan());
    }
    @Test void concurrentDelegateAndApproveHaveOneEffectiveWinner() throws Exception {
        long extra=extraUser();
        var submitted=submit(create(20000,30000),0,"race-delegate-submit"); var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->{ start.await(); try { delegations.delegate(manager,"demo.manager",submitted.firstTaskId(),1,0,extra,"交接","race-delegate"); return true; } catch(TravelFailure failure) { return false; } });
            var b=pool.submit(()->{ start.await(); try { approvals.decide(manager,"demo.manager",submitted.firstTaskId(),ApprovalStore.Action.APPROVE,1,0,"同意","race-approve"); return true; } catch(TravelFailure failure) { return false; } });
            start.countDown(); assertEquals(1,(a.get(20,TimeUnit.SECONDS)?1:0)+(b.get(20,TimeUnit.SECONDS)?1:0));
        }
        assertEquals(2,approvals.history(employee,"demo.employee",submitted.applicationId(),1,20).items().size());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM approval_task WHERE application_id=? AND status='PENDING'",Integer.class,submitted.applicationId()));
    }
    @Test void reminderFailureRollsBackTicketAndNotificationBeforeRetry() {
        var submitted=submit(create(20000,30000),0,"rollback-reminder-submit");
        jdbc.update("UPDATE approval_task SET activated_at=UTC_TIMESTAMP(6)-INTERVAL 25 HOUR WHERE id=?",submitted.firstTaskId());
        jdbc.execute("ALTER TABLE business_outbox ADD CONSTRAINT test_no_reminder CHECK(event_type<>'TASK_OVERDUE')");
        try { assertThrows(org.springframework.dao.DataAccessException.class,reminders::scan); }
        finally { jdbc.execute("ALTER TABLE business_outbox DROP CHECK test_no_reminder"); }
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM task_reminder",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM user_notification WHERE event_type='TASK_OVERDUE'",Integer.class));
        assertEquals(1,reminders.scan());
    }
}
