package com.bs.approval.application.business;

import com.bs.approval.application.travel.TravelAccess;
import com.bs.approval.domain.business.*;
import com.bs.approval.domain.travel.TravelFailure;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("mysql")
public class ReceiptWarningService {
    private final TravelAccess access;
    private final BusinessStore applications;
    private final ReceiptStore receipts;
    public ReceiptWarningService(TravelAccess access,BusinessStore applications,ReceiptStore receipts) {
        this.access=access; this.applications=applications; this.receipts=receipts;
    }
    @Transactional(readOnly=true) public Report warnings(String session,String username,String id) {
        long actor=access.reader(session,username).id();
        var current=applications.accessible(id,actor).orElseThrow(()->new TravelFailure(TravelFailure.Kind.NOT_FOUND,"申请不存在"));
        if(!current.type().equals("REIMBURSEMENT")) throw new TravelFailure(TravelFailure.Kind.NOT_FOUND,"报销单不存在");
        var hits=receipts.hits(id);
        var visible=applications.accessibleIds(hits.stream().map(ReceiptStore.Hit::matchedApplicationId).distinct().toList(),actor);
        var warnings=hits.stream().limit(100).map(hit->{
            boolean canRead=visible.contains(hit.matchedApplicationId());
            return new Warning(hit.kind(),canRead?hit.matchedApplicationId():null,
                    canRead?"发现另一张在用报销使用相同票据依据，请核对":"发现其他在用报销使用相同票据依据，原单详情需另行授权");
        }).toList();
        return new Report(warnings,receipts.count(id),hits.size()>100);
    }
    public record Warning(String kind,String matchedApplicationId,String message) {}
    public record Report(List<Warning> warnings,long count,boolean truncated) {}
}
