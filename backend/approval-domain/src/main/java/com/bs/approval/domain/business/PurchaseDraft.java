package com.bs.approval.domain.business;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import static com.bs.approval.domain.business.BusinessRules.*;

public record PurchaseDraft(String title, String reason, LocalDate expectedArrival, String project,
        Long budgetLimitCents, String notes, List<Line> lines, List<Quote> quotes,
        String selectedQuoteId, String selectionReason, String singleSourceReason, String overBudgetReason) implements BusinessDraft {
    public PurchaseDraft {
        title=text(title,200); reason=text(reason,2000); project=text(project,200); notes=text(notes,2000);
        selectionReason=text(selectionReason,2000); singleSourceReason=text(singleSourceReason,2000); overBudgetReason=text(overBudgetReason,2000);
        selectedQuoteId=id(selectedQuoteId); date(expectedArrival); money(budgetLimitCents,false);
        lines=items(lines,100); quotes=items(quotes,20);
        var ids=new HashSet<String>();
        for (var line:lines) if (!ids.add(line.id())) throw invalid("采购明细 ID 重复");
        ids.clear();
        for (var quote:quotes) if (!ids.add(quote.id())) throw invalid("报价 ID 重复");
    }
    public long totalCents() { long total=0; for(var line:lines) total=add(total,line.amountCents()); return total; }
    public boolean overBudget() { return budgetLimitCents!=null && totalCents()>budgetLimitCents; }
    public void validateSubmission() {
        required(title,"标题"); required(reason,"采购原因"); required(expectedArrival,"期望到货日期"); required(budgetLimitCents,"预算上限");
        if(lines.isEmpty()) throw invalid("采购明细不能为空");
        for(var line:lines) line.complete();
        if(quotes.isEmpty() || (quotes.size()<2 && singleSourceReason==null)) throw invalid("至少两家报价，或说明单一来源原因");
        var suppliers=new HashSet<String>();
        for(var quote:quotes) { quote.complete(); if(!suppliers.add(quote.supplier().toLowerCase(java.util.Locale.ROOT))) throw invalid("供应商名称重复"); }
        var selected=quotes.stream().filter(q->q.id().equals(selectedQuoteId)).findFirst().orElseThrow(()->invalid("拟选供应商必须来自本次报价"));
        required(selectionReason,"选择理由");
        if(selected.amountCents()!=totalCents()) throw invalid("拟选报价与采购明细总额必须采用同一含税口径且一致");
        if(overBudget()) required(overBudgetReason,"超预算说明");
    }
    public record Line(String id,String name,String specification,BigDecimal quantity,String unit,Long unitPriceCents) {
        public Line {
            id=BusinessRules.id(id); required(id,"明细 ID"); name=text(name,200); specification=text(specification,500); unit=text(unit,30);
            money(unitPriceCents,true);
            if(quantity!=null && (quantity.signum()<=0 || quantity.compareTo(new BigDecimal("1000000"))>0 || quantity.stripTrailingZeros().scale()>3)) throw invalid("数量必须为正且最多三位小数");
        }
        public long amountCents() {
            if(quantity==null || unitPriceCents==null) return 0;
            try { long amount=quantity.multiply(BigDecimal.valueOf(unitPriceCents)).setScale(0,RoundingMode.HALF_UP).longValueExact(); money(amount,true); return amount; }
            catch(ArithmeticException failure) { throw invalid("明细金额溢出"); }
        }
        void complete() { required(name,"物品名称"); required(specification,"规格"); required(quantity,"数量"); required(unit,"单位"); required(unitPriceCents,"单价"); amountCents(); }
    }
    public record Quote(String id,String supplier,LocalDate quotedOn,Long amountCents,String basis,
            boolean online,String purchaseUrl,List<String> attachmentIds) {
        public Quote {
            id=BusinessRules.id(id); required(id,"报价 ID"); supplier=text(supplier,200); basis=text(basis,2000); purchaseUrl=text(purchaseUrl,2000);
            date(quotedOn); money(amountCents,true); attachmentIds=items(attachmentIds,20); attachmentIds.forEach(BusinessRules::id);
            if(purchaseUrl!=null) {
                try { var uri=URI.create(purchaseUrl); if(!List.of("https","http").contains(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null) throw invalid("购买链接无效"); }
                catch(IllegalArgumentException failure) { throw invalid("购买链接无效"); }
            }
        }
        void complete() {
            required(supplier,"供应商"); required(quotedOn,"报价日期"); required(amountCents,"报价金额");
            if(attachmentIds.isEmpty() && basis==null) throw invalid("报价需附件或依据");
            if(online && (purchaseUrl==null || attachmentIds.isEmpty())) throw invalid("线上报价需购买链接和截图附件");
        }
    }
}
