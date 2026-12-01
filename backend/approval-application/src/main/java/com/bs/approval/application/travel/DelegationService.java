package com.bs.approval.application.travel;

import com.bs.approval.domain.travel.*;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("mysql")
public class DelegationService {
    private final DelegationCommands commands;
    private final TravelAccess access;
    private final ApprovalStore approvals;
    private final DelegationStore delegations;
    public DelegationService(DelegationCommands commands,TravelAccess access,ApprovalStore approvals,DelegationStore delegations) {
        this.commands=commands; this.access=access; this.approvals=approvals; this.delegations=delegations;
    }
    public DelegationStore.Result delegate(String session,String username,String taskId,long appVersion,long taskVersion,long target,String reason,String key) {
        return LockRetry.run(()->commands.delegate(session,username,taskId,appVersion,taskVersion,target,reason,key));
    }
    @Transactional(readOnly=true) public List<DelegationStore.Entry> history(String session,String username,String taskId) {
        long actor=access.reader(session,username).id();
        if(approvals.taskView(taskId,actor).isEmpty()) throw new TravelFailure(TravelFailure.Kind.NOT_FOUND,"任务不存在");
        return delegations.history(taskId);
    }
}
