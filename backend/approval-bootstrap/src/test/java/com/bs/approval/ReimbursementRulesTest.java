package com.bs.approval;

import com.bs.approval.domain.business.*;
import com.bs.approval.domain.travel.TravelFailure;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReimbursementRulesTest {
    static ReimbursementDraft.Expense expense(long amount,List<String> receipts,boolean missing) {
        return new ReimbursementDraft.Expense(UUID.randomUUID().toString(),"TRANSPORT",LocalDate.of(2026,12,1),
                "公务交通",amount,null,receipts,missing,missing?"公交无纸质票据":null);
    }
    static ReimbursementDraft draft(String source,List<ReimbursementDraft.Expense> expenses) {
        return new ReimbursementDraft("费用报销","业务费用",source,source==null?"独立办公支出":null,null,expenses);
    }
    @Test void totalsAreServerCalculatedAndNoReceiptIsExplicit() {
        var draft=draft(null,List.of(expense(101,List.of(),true),expense(202,List.of(),true),expense(303,List.of(),true)));
        assertEquals(606,draft.totalCents()); assertDoesNotThrow(draft::validateSubmission);
    }
    @Test void duplicateReceiptCannotBeUsedAcrossExpenses() {
        String receipt=UUID.randomUUID().toString();
        var draft=draft(null,List.of(expense(100,List.of(receipt),false),expense(200,List.of(receipt),false)));
        assertThrows(TravelFailure.class,draft::validateSubmission);
    }
    @Test void receiptAndNoReceiptCannotBeSilentlyOmitted() {
        assertThrows(TravelFailure.class,()->draft(null,List.of(expense(100,List.of(),false))).validateSubmission());
        assertThrows(TravelFailure.class,()->draft(null,List.of(expense(100,List.of(UUID.randomUUID().toString()),true))).validateSubmission());
        assertThrows(TravelFailure.class,()->new ReimbursementDraft("x","x",null,null,null,List.of(expense(100,List.of(),true))).validateSubmission());
    }
    @Test void invalidMoneyAndTypesAreRejected() {
        assertThrows(TravelFailure.class,()->expense(0,List.of(),true));
        assertThrows(TravelFailure.class,()->new ReimbursementDraft.Expense(UUID.randomUUID().toString(),"INVALID",null,null,100L,null,List.of(),false,null));
    }
}
