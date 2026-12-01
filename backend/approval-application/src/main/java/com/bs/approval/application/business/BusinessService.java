package com.bs.approval.application.business;

import com.bs.approval.application.travel.TravelAccess;
import com.bs.approval.domain.business.*;
import com.bs.approval.domain.business.BusinessStore.Type;
import com.bs.approval.domain.travel.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 固定采购/报销用例。共用审批执行器，但业务字段、金额与凭据规则独立校验。 */
@Service
@Profile("mysql")
public class BusinessService {
    private final TravelAccess access;
    private final BusinessStore store;
    private final WorkflowStore workflow;
    private final PrivateFiles files;
    private final ReceiptStore receipts;
    public BusinessService(TravelAccess access,BusinessStore store,WorkflowStore workflow,PrivateFiles files,ReceiptStore receipts) {
        this.receipts=receipts;
        this.access=access; this.store=store; this.workflow=workflow; this.files=files;
    }
    @Transactional public View create(String session,String username,Type type,BusinessDraft draft) {
        validateType(type,draft);
        var actor=access.writer(session,username);
        source(draft,actor.id());
        String id=UUID.randomUUID().toString();
        store.create(id,type,actor.id(),actor.departmentId(),draft);
        return view(store.detail(id,type),actor.id());
    }
    @Transactional public View update(String session,String username,Type type,String id,long version,BusinessDraft draft) {
        validateType(type,draft); validateVersion(version); BusinessRules.id(id);
        var actor=access.writer(session,username);
        var header=store.lockOwned(id,actor.id()); requireType(header,type); editable(header,version);
        source(draft,actor.id());
        if(!store.update(id,type,actor.id(),version,draft)) throw conflict();
        return view(store.detail(id,type),actor.id());
    }
    @Transactional public void delete(String session,String username,Type type,String id,long version) {
        validateVersion(version); BusinessRules.id(id);
        var actor=access.writer(session,username);
        var header=store.lockOwned(id,actor.id()); requireType(header,type); editable(header,version);
        if(!store.delete(id,type,actor.id(),version)) throw conflict();
    }
    @Transactional(readOnly=true) public View detail(String session,String username,Type type,String id) {
        var actor=access.reader(session,username);
        var header=readable(id,actor.id()); requireType(header,type);
        return view(store.detail(id,type),header.ownerId());
    }
    @Transactional(readOnly=true) public Page list(String session,String username,Type type,String status,int page,int size) {
        if(page<1 || page>10000 || size<1 || size>100 || (status!=null && !Set.of("DRAFT","IN_REVIEW","APPROVED","REJECTED","WITHDRAWN").contains(status))) throw BusinessRules.invalid("分页或状态无效");
        var actor=access.reader(session,username);
        var rows=store.list(actor.id(),type,status,(page-1)*size,size+1);
        return new Page(List.copyOf(rows.subList(0,Math.min(size,rows.size()))),page,size,rows.size()>size);
    }
    @Transactional public WorkflowStore.Submitted submit(String session,String username,Type type,String id,long version,String key) {
        validateVersion(version); BusinessRules.id(id);
        if(key==null || !key.matches("[A-Za-z0-9._:-]{8,128}")) throw BusinessRules.invalid("幂等键无效");
        var actor=access.writer(session,username);
        // 与差旅共用唯一提交幂等表；摘要包括业务类型，不能跨业务复用同一 key。
        String hash=Digests.sha256(("SUBMIT_"+type.name()+"\n"+id+"\n"+version).getBytes(StandardCharsets.UTF_8));
        var replay=workflow.claim(actor.id(),key,hash,id);
        if(replay.isPresent()) return replay.get();
        var initial=readable(id,actor.id());
        if(initial.ownerId()!=actor.id()) throw notFound();
        requireType(initial,type); editable(initial,version);
        var draft=store.detail(id,type).draft(); draft.validateSubmission();
        var route=workflow.resolveBusinessRoute(actor.id(),actor.departmentId(),draft.totalCents(),draft instanceof PurchaseDraft p && p.overBudget());
        String department=workflow.departmentName(actor.departmentId());
        var identities=draft instanceof ReimbursementDraft reimbursement?ReceiptFingerprints.of(reimbursement,workflow.attachments(id)):List.<ReceiptStore.Identity>of();
        receipts.lock(identities);
        var locked=store.lockOwned(id,actor.id()); requireType(locked,type); editable(locked,version);
        // 所有正文或附件写入都增加同一个申请版本，锁后复核即保证前读正文仍然有效。
        String linked=source(draft,actor.id());
        var attachments=workflow.attachments(id);
        validateFiles(draft,attachments);
        for(var file:attachments) {
            byte[] bytes=files.read(file.id());
            if(bytes.length!=file.sizeBytes() || !Digests.sha256(bytes).equals(file.sha256())) throw new StorageFailure(new IllegalStateException("附件校验失败"));
        }
        if(draft instanceof ReimbursementDraft) receipts.record(id,actor.id(),identities);
        var body=new java.util.LinkedHashMap<String,Object>();
        body.put("receiptWarningCount",draft instanceof ReimbursementDraft?receipts.count(id):0);
        body.put("applicationId",id); body.put("number",locked.number()); body.put("applicationType",type.name());
        body.put("originalApplicationId",locked.originalApplicationId());
        body.put("submittedVersion",version+1); body.put("draft",draft); body.put("totalCents",draft.totalCents());
        body.put("lineAmountsCents",lineAmounts(draft)); body.put("linkedApplicationSnapshot",linked);
        body.put("owner",Map.of("id",Long.toString(actor.id()),"displayName",actor.displayName()));
        body.put("department",Map.of("id",Long.toString(actor.departmentId()),"name",department)); body.put("attachments",attachments);
        var result=workflow.submitPrepared(actor.id(),actor.departmentId(),actor.displayName(),id,version,route,body,type.name()+"_SUBMITTED");
        workflow.complete(actor.id(),key,result);
        return result;
    }
    @Transactional(readOnly=true) public WorkflowStore.Snapshot snapshot(String session,String username,Type type,String id) {
        requireType(readable(id,access.reader(session,username).id()),type);
        return workflow.snapshot(id).orElseThrow(()->new TravelFailure(TravelFailure.Kind.NOT_FOUND,"申请尚未提交"));
    }
    private BusinessStore.Header readable(String id,long actor) { BusinessRules.id(id); return store.accessible(id,actor).orElseThrow(BusinessService::notFound); }
    private String source(BusinessDraft draft,long owner) {
        if(!(draft instanceof ReimbursementDraft r) || r.linkedApplicationId()==null) return null;
        return store.approvedSourceSnapshot(r.linkedApplicationId(),owner).orElseThrow(()->new TravelFailure(TravelFailure.Kind.INVALID,"只能关联本人已批准的差旅或采购"));
    }
    private View view(BusinessStore.Detail detail,long owner) { return new View(detail.application(),detail.draft(),lineAmounts(detail.draft()),source(detail.draft(),owner)); }
    private static List<Long> lineAmounts(BusinessDraft draft) {
        return draft instanceof PurchaseDraft p?p.lines().stream().map(PurchaseDraft.Line::amountCents).toList()
                :((ReimbursementDraft)draft).expenses().stream().map(e->e.amountCents()==null?0L:e.amountCents()).toList();
    }
    private static void validateFiles(BusinessDraft draft,List<Attachment> attachments) {
        var available=attachments.stream().collect(java.util.stream.Collectors.toMap(Attachment::id,a->a));
        if(draft instanceof PurchaseDraft purchase) {
            for(var quote:purchase.quotes()) {
                for(String id:quote.attachmentIds()) if(!available.containsKey(id)) throw BusinessRules.invalid("报价附件不属于当前申请或已删除");
                if(quote.online() && quote.attachmentIds().stream().noneMatch(id->Set.of("image/jpeg","image/png").contains(available.get(id).contentType()))) throw BusinessRules.invalid("线上报价必须有图片截图");
            }
        } else for(var expense:((ReimbursementDraft)draft).expenses()) {
            for(String id:expense.attachmentIds()) if(!available.containsKey(id)) throw BusinessRules.invalid("票据不属于当前报销单或已删除");
        }
    }
    public static void editable(BusinessStore.Header header,long version) {
        validateVersion(version); if(!header.status().equals("DRAFT") || header.version()!=version) throw conflict();
    }
    private static void validateVersion(long version) { if(version<0 || version==Long.MAX_VALUE) throw BusinessRules.invalid("版本无效"); }
    private static void validateType(Type type,BusinessDraft draft) {
        if(draft==null || (type==Type.PURCHASE && !(draft instanceof PurchaseDraft)) || (type==Type.REIMBURSEMENT && !(draft instanceof ReimbursementDraft))) throw BusinessRules.invalid("业务正文类型无效");
        draft.totalCents();
    }
    private static void requireType(BusinessStore.Header header,Type type) { if(!header.type().equals(type.name())) throw notFound(); }
    private static TravelFailure notFound() { return new TravelFailure(TravelFailure.Kind.NOT_FOUND,"申请不存在"); }
    private static TravelFailure conflict() { return new TravelFailure(TravelFailure.Kind.CONFLICT,"草稿版本或状态已变化"); }
    public record View(BusinessStore.Header application,BusinessDraft draft,List<Long> lineAmountsCents,String linkedApplicationSnapshot) {}
    public record Page(List<BusinessStore.Header> items,int page,int size,boolean hasNext) {}
}
