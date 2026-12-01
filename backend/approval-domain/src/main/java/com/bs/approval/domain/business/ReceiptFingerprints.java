package com.bs.approval.domain.business;

import com.bs.approval.domain.travel.Attachment;
import com.bs.approval.domain.travel.Digests;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class ReceiptFingerprints {
    private ReceiptFingerprints() {}
    public static List<ReceiptStore.Identity> of(ReimbursementDraft draft,List<Attachment> attachments) {
        var available=new HashMap<String,Attachment>(); attachments.forEach(file->available.put(file.id(),file));
        var result=new TreeSet<ReceiptStore.Identity>();
        for(var expense:draft.expenses()) {
            if(expense.withoutReceipt()) continue;
            for(String id:expense.attachmentIds()) {
                var attachment=available.get(id);
                if(attachment==null) throw BusinessRules.invalid("票据不属于当前报销单或已删除");
                result.add(new ReceiptStore.Identity("CONTENT_SHA256",attachment.sha256()));
            }
            String number=normalize(expense.receiptNumber());
            if(number!=null) result.add(new ReceiptStore.Identity("NUMBER",Digests.sha256(number.getBytes(StandardCharsets.UTF_8))));
        }
        return List.copyOf(result);
    }
    public static String normalize(String number) {
        if(number==null) return null;
        String value=number.strip().replace(" ","").replace("-","").toUpperCase(Locale.ROOT);
        return value.matches("[A-Z0-9]{4,64}")?value:null;
    }
}
