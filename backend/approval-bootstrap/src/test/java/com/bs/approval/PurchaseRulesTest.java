package com.bs.approval;

import com.bs.approval.domain.business.*;
import com.bs.approval.domain.travel.TravelFailure;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PurchaseRulesTest {
    static PurchaseDraft draft(long total,long budget) {
        String quote=UUID.randomUUID().toString();
        return new PurchaseDraft("采购设备","研发使用",LocalDate.of(2027,1,1),"研发项目",budget,null,
                List.of(new PurchaseDraft.Line(UUID.randomUUID().toString(),"设备","型号 A",BigDecimal.ONE,"台",total/2),
                        new PurchaseDraft.Line(UUID.randomUUID().toString(),"服务","一年",BigDecimal.ONE,"项",total-total/2)),
                List.of(new PurchaseDraft.Quote(quote,"供应商 A",LocalDate.of(2026,12,1),total,"线下书面报价",false,null,List.of()),
                        new PurchaseDraft.Quote(UUID.randomUUID().toString(),"供应商 B",LocalDate.of(2026,12,1),total+100,"电话报价",false,null,List.of())),
                quote,"综合质量与价格",null,total>budget?"项目实际需要":null);
    }
    @Test void exactMoneyAndFractionalQuantityUseDocumentedRounding() {
        var line=new PurchaseDraft.Line(UUID.randomUUID().toString(),"材料","规格",new BigDecimal("1.125"),"米",100L);
        assertEquals(113,line.amountCents());
        var draft=draft(10001,20000); assertEquals(10001,draft.totalCents()); assertDoesNotThrow(draft::validateSubmission);
    }
    @Test void quantityAndTotalBoundsRejectOverflow() {
        assertThrows(TravelFailure.class,()->new PurchaseDraft.Line(UUID.randomUUID().toString(),"x","x",new BigDecimal("1.0001"),"x",1L));
        var line=new PurchaseDraft.Line(UUID.randomUUID().toString(),"x","x",new BigDecimal("1000000"),"x",BusinessRules.MAX_CENTS);
        assertThrows(TravelFailure.class,line::amountCents);
    }
    @Test void singleSourceNeedsExplicitReasonAndSelectedQuoteMustMatchTotal() {
        var good=draft(10000,20000);
        var single=new PurchaseDraft(good.title(),good.reason(),good.expectedArrival(),good.project(),good.budgetLimitCents(),null,
                good.lines(),List.of(good.quotes().getFirst()),good.selectedQuoteId(),good.selectionReason(),null,null);
        assertThrows(TravelFailure.class,single::validateSubmission);
        var mismatch=new PurchaseDraft(good.title(),good.reason(),good.expectedArrival(),good.project(),good.budgetLimitCents(),null,
                good.lines(),good.quotes(),good.quotes().getLast().id(),"更好的服务",null,null);
        assertThrows(TravelFailure.class,mismatch::validateSubmission);
    }
    @Test void emptyDraftIsAllowedButCannotSubmit() {
        var empty=new PurchaseDraft(null,null,null,null,null,null,null,null,null,null,null,null);
        assertEquals(0,empty.totalCents()); assertThrows(TravelFailure.class,empty::validateSubmission);
    }
}
