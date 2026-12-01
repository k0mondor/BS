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
class GroupApprovalIT {
    static final String PASSWORD="Demo-test-password-123";
    static final Path ROOT=Path.of(System.getProperty("java.io.tmpdir"),"bs-group-it-"+UUID.randomUUID()).toAbsolutePath().normalize();
    @Container static final MySQLContainer MYSQL=new MySQLContainer(DockerImageName.parse(System.getProperty("test.mysql.image","mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
            .withDatabaseName("group_test").withUsername("group_test").withPassword("test-only-password");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",MYSQL::getJdbcUrl); r.add("spring.datasource.username",MYSQL::getUsername); r.add("spring.datasource.password",MYSQL::getPassword); r.add("approval.files.root",ROOT::toString);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired BusinessService business;
    @Autowired FixedPolicyService policies;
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
    @Test void allRequiresEveryVoteAndEachVoteIsIdempotent() {
        long extra=extraUser(); configure("ALL",extra); String other=extraSession();
        var submitted=submit(create(20000,30000),0,"submit-all-group");
        assertEquals(1,approvals.tasks(other,"group.reviewer","PENDING",1,20).items().size());
        var task=approvals.task(manager,"demo.manager",submitted.firstTaskId());
        var first=decide(manager,"demo.manager",task.id(),ApprovalStore.Action.APPROVE,"first-group-vote");
        assertNull(first.nextTaskId()); assertEquals("IN_REVIEW",first.status());
        assertEquals(first,approvals.decide(manager,"demo.manager",task.id(),ApprovalStore.Action.APPROVE,
                task.applicationVersion(),task.version(),"同意","first-group-vote"));
        assertTrue(approvals.tasks(manager,"demo.manager","PENDING",1,20).items().isEmpty());
        assertEquals(1,approvals.tasks(manager,"demo.manager","DONE",1,20).items().size());
        var second=decide(other,"group.reviewer",task.id(),ApprovalStore.Action.APPROVE,"second-group-vote");
        assertNotNull(second.nextTaskId());
        assertEquals(2,policies.votes(other,"group.reviewer",task.id()).stream().filter(v->v.status().equals("APPROVED")).count());
        assertEquals("APPROVED",approve(finance,"finance",second.nextTaskId()).status());
    }
    @Test void anyApproveCompletesAndCancelsOtherMember() {
        long extra=extraUser(); configure("ANY",extra); String other=extraSession();
        var submitted=submit(create(20000,30000),0,"submit-any-group");
        var first=decide(other,"group.reviewer",submitted.firstTaskId(),ApprovalStore.Action.APPROVE,"any-vote-approve");
        assertNotNull(first.nextTaskId());
        assertEquals(1,policies.votes(other,"group.reviewer",submitted.firstTaskId()).stream().filter(v->v.status().equals("CANCELLED")).count());
        assertThrows(TravelFailure.class,()->decide(manager,"demo.manager",submitted.firstTaskId(),ApprovalStore.Action.APPROVE,"late-any-vote"));
    }
    @Test void anyRejectWaitsForRemainingMemberAndAllRejectEndsApplication() {
        long extra=extraUser(); configure("ANY",extra); String other=extraSession();
        var submitted=submit(create(20000,30000),0,"submit-any-reject");
        var first=decide(manager,"demo.manager",submitted.firstTaskId(),ApprovalStore.Action.REJECT,"any-first-reject");
        assertEquals("IN_REVIEW",first.status());
        assertEquals("REJECTED",decide(other,"group.reviewer",submitted.firstTaskId(),ApprovalStore.Action.REJECT,"any-second-reject").status());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM approval_vote WHERE status='PENDING'",Integer.class));
    }
    @Test void allRejectAndWithdrawalCancelRemainingVotesAndTasks() {
        long extra=extraUser(); configure("ALL",extra); String other=extraSession();
        var submitted=submit(create(20000,30000),0,"submit-all-reject");
        assertEquals("REJECTED",decide(manager,"demo.manager",submitted.firstTaskId(),ApprovalStore.Action.REJECT,"all-first-reject").status());
        assertEquals("CANCELLED",policies.votes(other,"group.reviewer",submitted.firstTaskId()).stream().filter(v->v.userId().equals(Long.toString(extra))).findFirst().orElseThrow().status());
        var again=submit(create(20000,30000),0,"submit-withdraw-group");
        approvals.withdraw(employee,"demo.employee",again.applicationId(),1,null,"withdraw-group");
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM approval_vote WHERE status='PENDING'",Integer.class));
    }
    @Test void newConfigurationDoesNotRewriteExistingInstanceAndNonAdminCannotPublish() {
        var old=submit(create(20000,30000),0,"submit-old-single");
        long extra=extraUser(); configure("ALL",extra);
        assertEquals("SINGLE",approvals.task(manager,"demo.manager",old.firstTaskId()).decisionMode());
        assertNotNull(approve(manager,"manager",old.firstTaskId()).nextTaskId());
        assertThrows(TravelFailure.class,()->policies.publish(employee,"demo.employee",1,List.of(),"非法发布"));
        assertThrows(TravelFailure.class,()->policies.publish(admin,"demo.admin",1,List.of(),"旧版本发布"));
    }
    @Test void groupMembersCanReadAssignedDetailsButNotUnrelatedPeopleAndSelfApprovalIsRejected() {
        long extra=extraUser(); configure("ALL",extra); String other=extraSession();
        String id=create(20000,30000); submit(id,0,"read-group-details");
        assertNotNull(business.detail(other,"group.reviewer",BusinessStore.Type.PURCHASE,id));
        assertThrows(TravelFailure.class,()->business.detail(admin,"demo.admin",BusinessStore.Type.PURCHASE,id));
        long owner=jdbc.queryForObject("SELECT id FROM user_account WHERE username='demo.employee'",Long.class);
        jdbc.update("INSERT INTO user_role SELECT ?,id FROM `role` WHERE role_code='DEPARTMENT_MANAGER'",owner);
        configure("ALL",owner);
        assertThrows(TravelFailure.class,()->submit(create(20000,30000),0,"no-group-self-review"));
    }
    @Test void simultaneousAnyVotesProduceOneTransitionAndOneNextTask() throws Exception {
        long extra=extraUser(); configure("ANY",extra); String other=extraSession();
        var submitted=submit(create(20000,30000),0,"submit-racing-any");
        var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->{ start.await(); try { approvals.decide(manager,"demo.manager",submitted.firstTaskId(),ApprovalStore.Action.APPROVE,1,0,"同意","racing-any-first"); return true; } catch(TravelFailure failure) { return false; } });
            var b=pool.submit(()->{ start.await(); try { approvals.decide(other,"group.reviewer",submitted.firstTaskId(),ApprovalStore.Action.APPROVE,1,0,"同意","racing-any-second"); return true; } catch(TravelFailure failure) { return false; } });
            start.countDown(); assertEquals(1,(a.get(20,TimeUnit.SECONDS)?1:0)+(b.get(20,TimeUnit.SECONDS)?1:0));
        }
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM approval_task WHERE application_id=? AND status='PENDING'",Integer.class,submitted.applicationId()));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM approval_vote WHERE status='APPROVED'",Integer.class));
        assertEquals(2,approvals.history(employee,"demo.employee",submitted.applicationId(),1,20).items().size());
    }
}
