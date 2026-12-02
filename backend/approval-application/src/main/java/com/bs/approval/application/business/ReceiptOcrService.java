package com.bs.approval.application.business;

import com.bs.approval.application.travel.TravelAccess;
import com.bs.approval.domain.business.*;
import com.bs.approval.domain.ocr.*;
import com.bs.approval.domain.travel.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

@Service @Profile("mysql")
public class ReceiptOcrService {
    private final TravelAccess access;
    private final BusinessStore applications;
    private final WorkflowStore workflow;
    private final OcrStore jobs;
    private final boolean enabled;
    public ReceiptOcrService(TravelAccess access,BusinessStore applications,WorkflowStore workflow,OcrStore jobs,
            @Value("${approval.ocr.enabled:false}") boolean enabled) {
        this.access=access; this.applications=applications; this.workflow=workflow; this.jobs=jobs; this.enabled=enabled;
    }
    @Transactional(isolation=Isolation.READ_COMMITTED) public View start(String session,String user,String app,String attachment,long version,String key) {
        BusinessRules.id(app); BusinessRules.id(attachment); key(key);
        var actor=access.writer(session,user);
        String hash=hash("START\n"+app+"\n"+attachment+"\n"+version);
        var replay=jobs.request(actor.id(),key);
        if(replay.isPresent()) return replay(replay.get(),hash);
        if(!enabled) throw new OcrEngine.Unavailable();
        var header=applications.lockOwned(app,actor.id()); editable(header,version);
        var file=workflow.attachment(attachment).filter(f->f.applicationId().equals(app)).orElseThrow(ReceiptOcrService::notFound);
        if(jobs.count(app)>=100) throw BusinessRules.invalid("每份申请最多创建 100 次识别任务");
        return replay(jobs.create(UUID.randomUUID().toString(),app,attachment,actor.id(),key,hash,file.sha256(),file.contentType()),hash);
    }
    @Transactional(readOnly=true) public View get(String session,String user,String id) {
        BusinessRules.id(id);
        var actor=access.reader(session,user);
        var job=jobs.find(id).orElseThrow(ReceiptOcrService::notFound);
        if(applications.accessible(job.applicationId(),actor.id()).isEmpty()) throw notFound();
        return view(job);
    }
    public record Confirmation(long expectedVersion,String expenseId,String receiptNumber,LocalDate occurredOn,Long amountCents) {}
    public record Confirmed(String applicationId,long version,String jobId) {}
    // 取得申请锁后必须读取最新正文，避免早先任务查询建立的 RR 快照覆盖并发草稿编辑。
    @Transactional(isolation=Isolation.READ_COMMITTED) public Confirmed confirm(String session,String user,String id,Confirmation input,String key) {
        BusinessRules.id(id); key(key);
        if(input==null) throw BusinessRules.invalid("需要确认字段");
        BusinessRules.id(input.expenseId()); BusinessRules.required(input.expenseId(),"费用明细");
        BusinessRules.required(input.occurredOn(),"日期"); BusinessRules.date(input.occurredOn());
        BusinessRules.required(input.amountCents(),"金额"); BusinessRules.money(input.amountCents(),true);
        BusinessRules.text(input.receiptNumber(),100);
        var actor=access.writer(session,user);
        var initial=jobs.find(id).filter(j->j.ownerId()==actor.id()).orElseThrow(ReceiptOcrService::notFound);
        // 号码先转 Base64，避免分隔符产生摘要歧义；null 与空字符串保留区别。
        String number=input.receiptNumber()==null?"~":java.util.Base64.getEncoder().encodeToString(input.receiptNumber().getBytes(StandardCharsets.UTF_8));
        String hash=hash(input.expectedVersion()+"\n"+input.expenseId()+"\n"+number+"\n"+input.occurredOn()+"\n"+input.amountCents());
        // 全部交互按申请→任务的顺序加锁。识别工作线程只写任务，不持有申请锁。
        var header=applications.lockOwned(initial.applicationId(),actor.id());
        var job=jobs.lock(id);
        if(job.confirmedVersion()!=null) {
            if(!key.equals(job.confirmationKey()) || !hash.equals(job.confirmationHash())) throw conflict("该识别结果已确认");
            return new Confirmed(header.id(),job.confirmedVersion(),id);
        }
        editable(header,input.expectedVersion());
        if(!job.status().equals("SUCCEEDED")) throw conflict("识别尚未成功");
        if(workflow.attachment(job.attachmentId()).filter(f->f.applicationId().equals(header.id())).isEmpty()) throw notFound();
        var draft=(ReimbursementDraft)applications.detail(header.id(),BusinessStore.Type.REIMBURSEMENT).draft();
        var target=draft.expenses().stream().filter(e->e.id().equals(input.expenseId())).findFirst().orElseThrow(()->BusinessRules.invalid("费用明细不存在"));
        if(target.withoutReceipt() || !target.attachmentIds().contains(job.attachmentId())) throw BusinessRules.invalid("识别票据未关联此费用");
        var updated=new ReimbursementDraft.Expense(target.id(),target.type(),input.occurredOn(),target.purpose(),input.amountCents(),input.receiptNumber(),target.attachmentIds(),false,null);
        var expenses=draft.expenses().stream().map(e->e.id().equals(target.id())?updated:e).toList();
        var replacement=new ReimbursementDraft(draft.title(),draft.description(),draft.linkedApplicationId(),draft.independentReason(),draft.notes(),expenses);
        if(!applications.update(header.id(),BusinessStore.Type.REIMBURSEMENT,actor.id(),input.expectedVersion(),replacement)) throw conflict("草稿已经变化");
        jobs.confirm(id,key,hash,input.expectedVersion()+1,new OcrStore.ConfirmedFields(input.expectedVersion(),input.expenseId(),input.receiptNumber(),input.occurredOn(),input.amountCents()));
        return new Confirmed(header.id(),input.expectedVersion()+1,id);
    }
    private static void editable(BusinessStore.Header header,long version) {
        if(!header.type().equals("REIMBURSEMENT")) throw notFound();
        BusinessService.editable(header,version);
    }
    private View replay(OcrStore.Job job,String hash) { if(!hash.equals(job.requestHash())) throw conflict("幂等键已用于其他识别请求"); return view(job); }
    public record View(String id,String applicationId,String attachmentId,String status,int attempts,String error,OcrStore.Recognition recognition,Long confirmedVersion) {}
    private static View view(OcrStore.Job job) { return new View(job.id(),job.applicationId(),job.attachmentId(),job.status(),job.attempts(),job.error(),job.recognition(),job.confirmedVersion()); }
    private static void key(String key) { if(key==null || !key.matches("[A-Za-z0-9._:-]{8,128}")) throw BusinessRules.invalid("幂等键无效"); }
    private static String hash(String text) { return Digests.sha256(text.getBytes(StandardCharsets.UTF_8)); }
    private static TravelFailure notFound() { return new TravelFailure(TravelFailure.Kind.NOT_FOUND,"识别任务或附件不存在"); }
    private static TravelFailure conflict(String message) { return new TravelFailure(TravelFailure.Kind.CONFLICT,message); }
}
