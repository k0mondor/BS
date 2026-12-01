package com.bs.approval.domain.business;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static com.bs.approval.domain.business.BusinessRules.*;

public record ReimbursementDraft(String title,String description,String linkedApplicationId,String independentReason,
        String notes,List<Expense> expenses) implements BusinessDraft {
    public ReimbursementDraft {
        title=text(title,200); description=text(description,2000); linkedApplicationId=id(linkedApplicationId);
        independentReason=text(independentReason,2000); notes=text(notes,2000); expenses=items(expenses,100);
        var ids=new HashSet<String>();
        for(var expense:expenses) if(!ids.add(expense.id())) throw invalid("费用明细 ID 重复");
    }
    public long totalCents() { long total=0; for(var expense:expenses) if(expense.amountCents()!=null) total=add(total,expense.amountCents()); return total; }
    public void validateSubmission() {
        required(title,"标题"); required(description,"报销说明");
        if(linkedApplicationId==null) required(independentReason,"独立报销说明");
        if(expenses.isEmpty()) throw invalid("费用明细不能为空");
        var receipts=new HashSet<String>();
        for(var expense:expenses) {
            required(expense.type(),"费用类型"); required(expense.occurredOn(),"发生日期"); required(expense.purpose(),"用途"); required(expense.amountCents(),"金额");
            if(expense.withoutReceipt()) { required(expense.noReceiptReason(),"无票原因"); if(!expense.attachmentIds().isEmpty()) throw invalid("无票选项不能同时关联票据"); }
            else if(expense.attachmentIds().isEmpty()) throw invalid("每条费用需票据或明确无票原因");
            for(String receipt:expense.attachmentIds()) if(!receipts.add(receipt)) throw invalid("同单不能重复使用同一票据记录");
        }
        totalCents();
    }
    public record Expense(String id,String type,LocalDate occurredOn,String purpose,Long amountCents,
            String receiptNumber,List<String> attachmentIds,boolean withoutReceipt,String noReceiptReason) {
        public Expense {
            id=BusinessRules.id(id); required(id,"费用 ID"); type=text(type,30); purpose=text(purpose,1000); receiptNumber=text(receiptNumber,100); noReceiptReason=text(noReceiptReason,1000);
            if(type!=null && !Set.of("TRANSPORT","LODGING","MEALS","OFFICE","OTHER").contains(type)) throw invalid("费用类型无效");
            date(occurredOn); money(amountCents,true); attachmentIds=items(attachmentIds,20); attachmentIds.forEach(BusinessRules::id);
        }
    }
}
