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

@SpringBootTest(properties={"approval.demo.enabled=false","approval.files.cleanup-enabled=false",
        "approval.auth.secret=YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXowMTIzNDU2Nzg="})
@ActiveProfiles({"mysql","local"}) @Testcontainers @AutoConfigureMockMvc
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class QueryIT {
    static final String PASSWORD="Demo-test-password-123";
    static final Path ROOT=Path.of(System.getProperty("java.io.tmpdir"),"bs-query-it-"+UUID.randomUUID()).toAbsolutePath().normalize();
    @Container static final MySQLContainer MYSQL=new MySQLContainer(DockerImageName.parse(System.getProperty("test.mysql.image","mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
            .withDatabaseName("query_test").withUsername("query_test").withPassword("test-only-password");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",MYSQL::getJdbcUrl); r.add("spring.datasource.username",MYSQL::getUsername); r.add("spring.datasource.password",MYSQL::getPassword); r.add("approval.files.root",ROOT::toString);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired BusinessService business;
    @Autowired com.bs.approval.application.query.QueryService queries;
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
    static final java.time.LocalDate DAY=java.time.LocalDate.of(2026,12,1);
    com.bs.approval.domain.query.ApplicationQuery.Filter filter(String type,String status,String keyword) {
        return new com.bs.approval.domain.query.ApplicationQuery.Filter(type,status,DAY,DAY,keyword,
                com.bs.approval.domain.query.ApplicationQuery.DateBy.SUBMITTED);
    }
    String fixture(String owner,String type,String status,long cents,String utc,String title) {
        String id=UUID.randomUUID().toString();
        long user=jdbc.queryForObject("SELECT id FROM user_account WHERE username=?",Long.class,"demo."+owner);
        long department=jdbc.queryForObject("SELECT department_id FROM user_account WHERE id=?",Long.class,user);
        jdbc.update("""
                INSERT INTO approval_application(id,application_number,application_type,owner_id,department_id,title,status,
                budget_cents,created_at,updated_at,submitted_at) VALUES (?,?,?,?,?,?,?,?,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6),?)
                """,id,"Q-"+id,type,user,department,title,status,cents,
                utc==null?null:java.time.LocalDateTime.parse(utc));
        return id;
    }
    com.bs.approval.application.query.QueryService.Statistics stats(String session,String name,
            com.bs.approval.domain.query.ApplicationQuery.Scope scope) {
        return queries.statistics(session,"demo."+name,scope,null,DAY,DAY);
    }
    @Test void beijingBoundariesAreInclusiveStartAndExclusiveNextDay() {
        fixture("employee","TRAVEL","APPROVED",100,"2026-11-30T15:59:59","before");
        String first=fixture("employee","TRAVEL","APPROVED",200,"2026-11-30T16:00:00","start");
        String last=fixture("employee","TRAVEL","REJECTED",300,"2026-12-01T15:59:59","end");
        fixture("employee","TRAVEL","APPROVED",400,"2026-12-01T16:00:00","after");
        var page=queries.applications(employee,"demo.employee",filter(null,null,null),1,20);
        assertEquals(Set.of(first,last),page.items().stream().map(com.bs.approval.domain.query.QueryStore.Row::id).collect(java.util.stream.Collectors.toSet()));
        var stats=stats(employee,"employee",com.bs.approval.domain.query.ApplicationQuery.Scope.PERSONAL);
        assertEquals(2,stats.buckets().stream().mapToLong(com.bs.approval.domain.query.QueryStore.Bucket::count).sum());
        assertEquals(List.of("2026-12-01"),stats.daily().stream().map(com.bs.approval.domain.query.QueryStore.Daily::date).distinct().toList());
    }
    @Test void approvedAmountsAreSeparateByTypeAndDoNotIncludeDraftOrRejectedMoney() {
        fixture("employee","TRAVEL","APPROVED",10000,"2026-12-01T01:00:00","travel");
        String purchase=fixture("employee","PURCHASE","APPROVED",20000,"2026-12-01T01:00:00","purchase");
        String reimbursement=fixture("employee","REIMBURSEMENT","APPROVED",15000,"2026-12-01T01:00:00","reimbursement");
        jdbc.update("UPDATE approval_application SET original_application_id=? WHERE id=?",purchase,reimbursement);
        fixture("employee","PURCHASE","REJECTED",900000,"2026-12-01T01:00:00","rejected");
        fixture("employee","PURCHASE","WITHDRAWN",800000,"2026-12-01T01:00:00","withdrawn");
        fixture("employee","PURCHASE","DRAFT",700000,null,"draft");
        var result=stats(employee,"employee",com.bs.approval.domain.query.ApplicationQuery.Scope.PERSONAL);
        var amounts=result.buckets().stream().filter(b->b.status().equals("APPROVED")).collect(java.util.stream.Collectors.toMap(
                com.bs.approval.domain.query.QueryStore.Bucket::type,com.bs.approval.domain.query.QueryStore.Bucket::approvedAmountCents));
        assertEquals(Map.of("TRAVEL","10000","PURCHASE","20000","REIMBURSEMENT","15000"),amounts);
        assertEquals(1,result.allTimeDraftCount());
        assertFalse(result.buckets().stream().anyMatch(b->b.status().equals("DRAFT")));
        assertTrue(result.buckets().stream().filter(b->!b.status().equals("APPROVED")).allMatch(b->b.approvedAmountCents().equals("0")));
    }
    @Test void departmentScopeRequiresActualManagerAndDoesNotGrantBodyAccess() {
        String employeeApplication=fixture("employee","TRAVEL","APPROVED",100,"2026-12-01T01:00:00","rd");
        jdbc.update("INSERT INTO travel_detail(application_id) VALUES (?)",employeeApplication);
        fixture("finance","TRAVEL","APPROVED",900000,"2026-12-01T01:00:00","finance");
        var scope=com.bs.approval.domain.query.ApplicationQuery.Scope.DEPARTMENT;
        var result=stats(manager,"manager",scope);
        assertEquals(1,result.buckets().stream().mapToLong(com.bs.approval.domain.query.QueryStore.Bucket::count).sum());
        assertNull(result.tasks()); assertNull(result.allTimeDraftCount());
        assertThrows(TravelFailure.class,()->stats(employee,"employee",scope));
        assertThrows(TravelFailure.class,()->stats(admin,"admin",scope));
        assertThrows(TravelFailure.class,()->stats(finance,"finance",scope));
        assertThrows(TravelFailure.class,()->travel.detail(manager,"demo.manager",employeeApplication));
        jdbc.update("UPDATE department SET manager_user_id=NULL WHERE manager_user_id=(SELECT id FROM user_account WHERE username='demo.manager')");
        assertThrows(TravelFailure.class,()->stats(manager,"manager",scope));
    }
    @Test void revokedRoleTakesEffectWithoutStatisticsCache() {
        var scope=com.bs.approval.domain.query.ApplicationQuery.Scope.DEPARTMENT;
        assertNotNull(stats(manager,"manager",scope));
        jdbc.update("DELETE ur FROM user_role ur JOIN `role` r ON r.id=ur.role_id JOIN user_account u ON u.id=ur.user_id WHERE u.username='demo.manager' AND r.role_code='DEPARTMENT_MANAGER'");
        assertThrows(TravelFailure.class,()->stats(manager,"manager",scope));
        assertTrue(stats(manager,"manager",com.bs.approval.domain.query.ApplicationQuery.Scope.PERSONAL).buckets().isEmpty());
    }
    @Test void roleAloneAndDisabledDepartmentDoNotGrantDepartmentStatistics() throws Exception {
        var scope=com.bs.approval.domain.query.ApplicationQuery.Scope.DEPARTMENT;
        jdbc.update("""
                INSERT INTO user_role(user_id,role_id)
                SELECT u.id,r.id FROM user_account u CROSS JOIN `role` r
                WHERE u.username='demo.finance' AND r.role_code='DEPARTMENT_MANAGER'
                """);
        assertThrows(TravelFailure.class,()->stats(finance,"finance",scope));
        fixture("employee","TRAVEL","APPROVED",100,"2026-12-01T01:00:00","rd");
        fixture("finance","TRAVEL","APPROVED",900000,"2026-12-01T01:00:00","finance");
        String token=auth.login("demo.manager",PASSWORD).accessToken();
        long other=jdbc.queryForObject("SELECT department_id FROM user_account WHERE username='demo.finance'",Long.class);
        mvc.perform(get("/api/v1/statistics?scope=DEPARTMENT&from=2026-12-01&to=2026-12-01&departmentId="+other)
                .header("Authorization","Bearer "+token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buckets[0].count").value(1));
        jdbc.update("UPDATE department SET status='DISABLED' WHERE manager_user_id=(SELECT id FROM user_account WHERE username='demo.manager')");
        assertThrows(TravelFailure.class,()->stats(manager,"manager",scope));
    }
    @Test void draftsCanBeSearchedByCreationDateWithoutEnteringSubmittedStatistics() {
        String id=fixture("employee","TRAVEL","DRAFT",100,null,"draft");
        jdbc.update("UPDATE approval_application SET created_at='2026-12-01 01:00:00' WHERE id=?",id);
        var created=new com.bs.approval.domain.query.ApplicationQuery.Filter("TRAVEL","DRAFT",DAY,DAY,null,
                com.bs.approval.domain.query.ApplicationQuery.DateBy.CREATED);
        assertEquals(id,queries.applications(employee,"demo.employee",created,1,20).items().getFirst().id());
        assertTrue(queries.applications(employee,"demo.employee",filter("TRAVEL","DRAFT",null),1,20).items().isEmpty());
        assertTrue(stats(employee,"employee",com.bs.approval.domain.query.ApplicationQuery.Scope.PERSONAL).buckets().isEmpty());
    }
    @Test void personalQueryEscapesWildcardsPaginatesAndRejectsCrossUserSearch() {
        fixture("employee","TRAVEL","APPROVED",100,"2026-12-01T01:00:00","100%_literal");
        fixture("employee","PURCHASE","APPROVED",200,"2026-12-01T01:00:00","100-other");
        fixture("finance","TRAVEL","APPROVED",300,"2026-12-01T01:00:00","100%_literal");
        assertEquals(1,queries.applications(employee,"demo.employee",filter(null,null,"%_"),1,20).items().size());
        assertTrue(queries.applications(employee,"demo.employee",filter(null,null,"' OR 1=1 --"),1,20).items().isEmpty());
        var first=queries.applications(employee,"demo.employee",filter(null,null,null),1,1);
        var second=queries.applications(employee,"demo.employee",filter(null,null,null),2,1);
        assertTrue(first.hasNext()); assertFalse(second.hasNext());
        assertNotEquals(first.items().getFirst().id(),second.items().getFirst().id());
        assertEquals("PURCHASE",queries.applications(employee,"demo.employee",filter("PURCHASE","APPROVED",null),1,20).items().getFirst().type());
    }
    @Test void taskStatisticsExcludeFutureNodesAndTrackApprovedRejectedCancelled() {
        var submitted=submit(create(20000,30000),0,"statistics-submit");
        jdbc.update("UPDATE approval_application SET submitted_at='2026-12-01 01:00:00' WHERE id=?",submitted.applicationId());
        var scope=com.bs.approval.domain.query.ApplicationQuery.Scope.PERSONAL;
        assertEquals(1,stats(manager,"manager",scope).tasks().pending());
        assertEquals(0,stats(finance,"finance",scope).tasks().pending());
        var next=approve(manager,"manager",submitted.firstTaskId());
        assertEquals(1,stats(manager,"manager",scope).tasks().done());
        assertEquals(1,stats(finance,"finance",scope).tasks().pending());
        approvals.withdraw(employee,"demo.employee",submitted.applicationId(),next.applicationVersion(),null,"statistics-withdraw");
        assertEquals(0,stats(finance,"finance",scope).tasks().pending());
        assertEquals(1,stats(finance,"finance",scope).tasks().cancelled());
    }
    @Test void emptyRangeAndInvalidInputsHaveExplicitResponses() throws Exception {
        var empty=stats(employee,"employee",com.bs.approval.domain.query.ApplicationQuery.Scope.PERSONAL);
        assertTrue(empty.buckets().isEmpty()); assertTrue(empty.daily().isEmpty());
        String token=auth.login("demo.employee",PASSWORD).accessToken();
        mvc.perform(get("/api/v1/statistics")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/statistics?scope=DEPARTMENT").header("Authorization","Bearer "+token)).andExpect(status().isForbidden());
        for(String path:List.of("/api/v1/statistics?scope=GLOBAL","/api/v1/statistics?from=2026-12-01",
                "/api/v1/statistics?from=2026-12-02&to=2026-12-01","/api/v1/statistics?type=OTHER",
                "/api/v1/applications?page=0","/api/v1/statistics?from=2025-01-01&to=2026-12-01")) {
            mvc.perform(get(path).header("Authorization","Bearer "+token)).andExpect(status().isBadRequest());
        }
    }
    @Test void aggregateMoneyIsReturnedAsExactStringBeyondJavascriptSafeInteger() throws Exception {
        for(int i=0;i<91;i++) fixture("employee","PURCHASE","APPROVED",100000000000000L,"2026-12-01T01:00:00","large");
        var result=stats(employee,"employee",com.bs.approval.domain.query.ApplicationQuery.Scope.PERSONAL);
        assertEquals("9100000000000000",result.buckets().getFirst().approvedAmountCents());
    }
}
