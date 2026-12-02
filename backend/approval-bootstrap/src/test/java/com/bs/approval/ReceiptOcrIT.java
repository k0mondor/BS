package com.bs.approval;

import com.bs.approval.application.business.*;
import com.bs.approval.application.identity.AuthService;
import com.bs.approval.application.travel.AttachmentService;
import com.bs.approval.domain.business.*;
import com.bs.approval.domain.ocr.*;
import com.bs.approval.domain.travel.*;
import com.bs.approval.infrastructure.identity.LocalDemoDataInitializer;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import static org.junit.jupiter.api.Assertions.*;

/** 真实 MySQL 验证队列/业务事务；此类的识别引擎为确定性替身，真实 OCR 另行验收。 */
@SpringBootTest(properties={"approval.reminders.enabled=false","approval.demo.enabled=false","approval.files.cleanup-enabled=false",
    "approval.ocr.enabled=true","approval.ocr.endpoint=http://127.0.0.1:1/recognize","approval.ocr.allow-local-http=true",
    "approval.ocr.token=ocr-integration-test-secret-123456","approval.ocr.poll-ms=3600000",
    "approval.auth.secret=YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXowMTIzNDU2Nzg="})
@ActiveProfiles({"mysql","local"}) @Testcontainers @DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class ReceiptOcrIT {
    static final String PASSWORD="Demo-test-password-123";
    static final Path ROOT=Path.of(System.getProperty("java.io.tmpdir"),"bs-ocr-it-"+UUID.randomUUID()).toAbsolutePath().normalize();
    @Container static final MySQLContainer MYSQL=new MySQLContainer(DockerImageName.parse(System.getProperty("test.mysql.image","mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
        .withDatabaseName("ocr_test").withUsername("ocr_test").withPassword("test-only-password");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",MYSQL::getJdbcUrl); r.add("spring.datasource.username",MYSQL::getUsername); r.add("spring.datasource.password",MYSQL::getPassword); r.add("approval.files.root",ROOT::toString);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired BusinessService business;
    @Autowired ReceiptOcrService ocr;
    @Autowired OcrStore jobs;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    com.bs.approval.infrastructure.ocr.JdbcOcrStore jobsSpy;
    @Autowired PrivateFiles files;
    @Autowired AuthService auth;
    @Autowired AttachmentService attachments;
    @Autowired LocalDemoDataInitializer initializer;
    String employee,manager;
    @BeforeEach void reset() {
        for(String table:List.of("receipt_ocr_job","receipt_warning","receipt_fingerprint","receipt_identity","task_reminder","task_delegation","task_delegation_request","approval_vote","fixed_rule_audit","fixed_rule_group")) jdbc.update("DELETE FROM "+table);
        jdbc.update("UPDATE current_travel_rule SET version_id=1 WHERE id=1");
        for(String table:List.of("approval_operation","submission_idempotency","user_notification","business_outbox","approval_history","approval_task","submission_snapshot","application_attachment","business_document","approval_application","department_confirmation_audit","login_session","travel_approver_substitute")) jdbc.update("DELETE FROM "+table);
        jdbc.update("UPDATE travel_rule_version SET finance_user_id=NULL,leader_user_id=NULL");
        jdbc.update("UPDATE department SET manager_user_id=NULL,status='ACTIVE'"); jdbc.update("DELETE FROM user_role"); jdbc.update("DELETE FROM user_account");
        initializer.initialize(PASSWORD); employee=login("employee"); manager=login("manager");
    }
    @AfterAll static void cleanup() throws Exception {
        if(!Files.exists(ROOT)) return;
        assertTrue(ROOT.startsWith(Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize()));
        try(var paths=Files.list(ROOT)) { for(var path:paths.toList()) { assertTrue(path.getFileName().toString().matches("[0-9a-f-]{36}")); Files.delete(path); } }
        Files.delete(ROOT);
    }
    String login(String name) { auth.login("demo."+name,PASSWORD); return jdbc.queryForObject("SELECT session_id FROM login_session s JOIN user_account u ON u.id=s.user_id WHERE username=?",String.class,"demo."+name); }
    record Prepared(String app,String file,String expense) {}
    Prepared prepare() {
        String app=business.create(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,ReimbursementRulesTest.draft(null,List.of())).application().id();
        var file=attachments.upload(employee,"demo.employee",app,0,"receipt.pdf","application/pdf","%PDF-1.4\nOCR test\n%%EOF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        String expense=UUID.randomUUID().toString();
        business.update(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,app,1,ReimbursementRulesTest.draft(null,List.of(new ReimbursementDraft.Expense(expense,"OFFICE",LocalDate.of(2026,12,1),"办公",100L,null,List.of(file.attachment().id()),false,null))));
        return new Prepared(app,file.attachment().id(),expense);
    }
    ReceiptOcrService.View start(Prepared p) { return ocr.start(employee,"demo.employee",p.app(),p.file(),2,"ocr-start-"+p.app()); }
    OcrStore.Recognition recognized() { return new OcrStore.Recognition("test-engine","Invoice Number AB1234\nTotal 9.99",false,"AB1234",LocalDate.of(2026,12,1),999L); }
    void run(OcrEngine engine) { try(var worker=new ReceiptOcrWorker(jobs,engine,files,2,2,90,3)) { worker.runOne(); } }
    ReceiptOcrService.Confirmation confirmation(Prepared p,long version) { return new ReceiptOcrService.Confirmation(version,p.expense(),"USER-CORRECTED",LocalDate.of(2026,12,2),1200L); }
    @Test void recognitionDoesNotChangeDraftAndExplicitConfirmationIsIdempotent() {
        var p=prepare(); var job=start(p); assertEquals(job.id(),start(p).id());
        run((mime,bytes)->recognized());
        assertEquals("SUCCEEDED",ocr.get(employee,"demo.employee",job.id()).status());
        assertEquals(2,business.detail(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,p.app()).application().version());
        var confirmed=ocr.confirm(employee,"demo.employee",job.id(),confirmation(p,2),"confirm-receipt-1");
        assertEquals(3,confirmed.version());
        var draft=(ReimbursementDraft)business.detail(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,p.app()).draft();
        assertEquals(1200,draft.totalCents()); assertEquals("USER-CORRECTED",draft.expenses().getFirst().receiptNumber());
        assertEquals("AB1234",ocr.get(employee,"demo.employee",job.id()).recognition().receiptNumber());
        assertEquals(confirmed,ocr.confirm(employee,"demo.employee",job.id(),confirmation(p,2),"confirm-receipt-1"));
        assertThrows(TravelFailure.class,()->ocr.confirm(employee,"demo.employee",job.id(),confirmation(p,3),"confirm-receipt-2"));
    }
    @Test void otherUserCannotReadOrConfirmDraftJob() {
        var p=prepare(); var job=start(p); run((m,b)->recognized());
        assertThrows(TravelFailure.class,()->ocr.get(manager,"demo.manager",job.id()));
        assertThrows(TravelFailure.class,()->ocr.confirm(manager,"demo.manager",job.id(),confirmation(p,2),"foreign-confirm-1"));
        business.submit(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,p.app(),2,"ocr-submit-permission");
        assertEquals("SUCCEEDED",ocr.get(manager,"demo.manager",job.id()).status());
        assertThrows(TravelFailure.class,()->ocr.confirm(employee,"demo.employee",job.id(),confirmation(p,3),"submitted-confirm"));
    }
    @Test void staleVersionAndUnlinkedExpenseDoNotOverwriteManualEdits() {
        var p=prepare(); var job=start(p); run((m,b)->recognized());
        assertThrows(TravelFailure.class,()->ocr.confirm(employee,"demo.employee",job.id(),confirmation(p,1),"stale-confirm-1"));
        var wrong=new ReceiptOcrService.Confirmation(2,UUID.randomUUID().toString(),null,LocalDate.of(2026,12,1),100L);
        assertThrows(TravelFailure.class,()->ocr.confirm(employee,"demo.employee",job.id(),wrong,"wrong-line-confirm"));
        assertNull(jobs.find(job.id()).orElseThrow().confirmedVersion());
    }
    @Test void transientFailureRetriesButPermanentFailureStops() {
        var p=prepare(); var job=start(p);
        run((m,b)->{throw new OcrEngine.Failure("HTTP_429",false);});
        assertEquals("PENDING",jobs.find(job.id()).orElseThrow().status());
        jdbc.update("UPDATE receipt_ocr_job SET available_at=UTC_TIMESTAMP(6)");
        run((m,b)->{throw new OcrEngine.Failure("HTTP_422",true);});
        assertEquals("FAILED",jobs.find(job.id()).orElseThrow().status()); assertEquals(2,jobs.find(job.id()).orElseThrow().attempts());
        assertTrue(jobs.claim(90,3).isEmpty());
    }
    @Test void expiredLeaseCannotWriteOverNewWorkerResult() {
        var p=prepare(); var job=start(p); var old=jobs.claim(90,3).orElseThrow();
        jdbc.update("UPDATE receipt_ocr_job SET available_at=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 1 SECOND),lease_until=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 1 SECOND)");
        var current=jobs.claim(90,3).orElseThrow();
        assertFalse(jobs.complete(old,recognized())); assertFalse(jobs.fail(old,true,"OLD_WORKER",0));
        assertTrue(jobs.complete(current,recognized())); assertEquals("SUCCEEDED",jobs.find(job.id()).orElseThrow().status());
    }
    @Test void corruptedPrivateFileFailsBeforeSendingToEngine() {
        var p=prepare(); var job=start(p);
        corruptFile(p.file());
        run((m,b)->{fail("corrupt content sent to OCR"); return recognized();});
        assertEquals("CONTENT_CHANGED",jobs.find(job.id()).orElseThrow().error());
    }
    private void corruptFile(String file) { try { Files.writeString(ROOT.resolve(file),"corrupted"); } catch(java.io.IOException failure) { throw new AssertionError(failure); } }
    @Test void confirmationFailureRollsBackBusinessUpdate() {
        var p=prepare(); var job=start(p); run((m,b)->recognized());
        jdbc.execute("ALTER TABLE receipt_ocr_job ADD CONSTRAINT test_no_confirm CHECK(confirmed_version IS NULL)");
        try { assertThrows(org.springframework.dao.DataAccessException.class,()->ocr.confirm(employee,"demo.employee",job.id(),confirmation(p,2),"rollback-confirm-1")); }
        finally { jdbc.execute("ALTER TABLE receipt_ocr_job DROP CHECK test_no_confirm"); }
        assertEquals(2,business.detail(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,p.app()).application().version());
        assertNull(jobs.find(job.id()).orElseThrow().confirmedVersion());
        assertEquals(3,ocr.confirm(employee,"demo.employee",job.id(),confirmation(p,2),"rollback-confirm-1").version());
    }
    @Test void concurrentConfirmationOnlyUpdatesDraftOnce() throws Exception {
        var p=prepare(); var job=start(p); run((m,b)->recognized());
        var barrier=new CyclicBarrier(2);
        try(var pool=Executors.newFixedThreadPool(2)) {
            Callable<ReceiptOcrService.Confirmed> action=()->{barrier.await(); return ocr.confirm(employee,"demo.employee",job.id(),confirmation(p,2),"parallel-confirm-1");};
            var a=pool.submit(action); var b=pool.submit(action);
            assertEquals(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
        }
        assertEquals(3,business.detail(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,p.app()).application().version());
    }
    @Test void requestKeyCannotBeReusedForOtherParameters() {
        var p=prepare(); start(p);
        assertThrows(TravelFailure.class,()->ocr.start(employee,"demo.employee",p.app(),p.file(),1,"ocr-start-"+p.app()));
    }
    @Test void concurrentDraftEditRemainsVisibleAfterTakingApplicationLock() throws Exception {
        var p=prepare(); var job=start(p); run((m,b)->recognized());
        var observed=new CountDownLatch(1); var resume=new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation->{
            Object found=invocation.callRealMethod(); observed.countDown();
            if(!resume.await(10,TimeUnit.SECONDS)) throw new AssertionError("confirmation synchronization timed out");
            return found;
        }).when(jobsSpy).find(job.id());
        try(var pool=Executors.newSingleThreadExecutor()) {
            var future=pool.submit(()->ocr.confirm(employee,"demo.employee",job.id(),confirmation(p,3),"concurrent-draft-confirm"));
            try {
                assertTrue(observed.await(5,TimeUnit.SECONDS));
                var old=(ReimbursementDraft)business.detail(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,p.app()).draft();
                var edited=new ReimbursementDraft("并发修改后的标题",old.description(),old.linkedApplicationId(),old.independentReason(),old.notes(),old.expenses());
                business.update(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,p.app(),2,edited);
            } finally { resume.countDown(); }
            assertEquals(4,future.get(10,TimeUnit.SECONDS).version());
        } finally { resume.countDown(); org.mockito.Mockito.doCallRealMethod().when(jobsSpy).find(job.id()); }
        var current=business.detail(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,p.app());
        assertEquals("并发修改后的标题",current.draft().title()); assertEquals(1200,current.draft().totalCents());
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="test.ocr.endpoint",matches=".+")
    void realGatewayRecognizesReceiptThenUserConfirmsAndSubmits() throws Exception {
        var image=new java.awt.image.BufferedImage(1100,400,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var graphics=image.createGraphics();
        try {
            graphics.setColor(java.awt.Color.WHITE); graphics.fillRect(0,0,1100,400);
            graphics.setColor(java.awt.Color.BLACK); graphics.setFont(new java.awt.Font("Arial",java.awt.Font.PLAIN,44));
            graphics.drawString("INVOICE NUMBER: AB123456",40,80);
            graphics.drawString("DATE: 2026-12-01",40,180); graphics.drawString("TOTAL: 123.45",40,280);
        } finally { graphics.dispose(); }
        var bytes=new java.io.ByteArrayOutputStream(); javax.imageio.ImageIO.write(image,"PNG",bytes);
        var p=prepare();
        var uploaded=attachments.upload(employee,"demo.employee",p.app(),2,"real-receipt.png","image/png",bytes.toByteArray());
        var draft=(ReimbursementDraft)business.detail(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,p.app()).draft();
        var expense=draft.expenses().getFirst();
        business.update(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,p.app(),3,ReimbursementRulesTest.draft(null,List.of(new ReimbursementDraft.Expense(expense.id(),expense.type(),expense.occurredOn(),expense.purpose(),expense.amountCents(),null,List.of(uploaded.attachment().id()),false,null))));
        var job=ocr.start(employee,"demo.employee",p.app(),uploaded.attachment().id(),4,"real-ocr-job-start");
        try(var engine=new com.bs.approval.infrastructure.ocr.HttpOcrEngine(new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules(),java.net.URI.create(System.getProperty("test.ocr.endpoint")),"synthetic-smoke-token-for-local-testing",java.time.Duration.ofSeconds(45),true)) { run(engine); }
        var result=ocr.get(employee,"demo.employee",job.id()); assertEquals("SUCCEEDED",result.status());
        assertEquals("AB123456",result.recognition().receiptNumber()); assertEquals(12345,result.recognition().amountCents());
        var confirmation=new ReceiptOcrService.Confirmation(4,p.expense(),result.recognition().receiptNumber(),result.recognition().occurredOn(),result.recognition().amountCents());
        assertEquals(5,ocr.confirm(employee,"demo.employee",job.id(),confirmation,"real-ocr-confirm").version());
        assertEquals("IN_REVIEW",business.submit(employee,"demo.employee",BusinessStore.Type.REIMBURSEMENT,p.app(),5,"real-ocr-submit").status());
    }
}
