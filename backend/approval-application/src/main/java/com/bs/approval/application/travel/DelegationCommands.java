package com.bs.approval.application.travel;

import com.bs.approval.domain.travel.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("mysql")
public class DelegationCommands {
    private final TravelAccess access;
    private final ApprovalStore approvals;
    private final DelegationStore delegations;
    public DelegationCommands(TravelAccess access,ApprovalStore approvals,DelegationStore delegations) { this.access=access; this.approvals=approvals; this.delegations=delegations; }
    @Transactional public DelegationStore.Result delegate(String session,String username,String taskId,long appVersion,long taskVersion,long target,String reason,String key) {
        if(taskId==null || !taskId.matches("[0-9a-f-]{36}") || appVersion<0 || appVersion==Long.MAX_VALUE || taskVersion<0 || taskVersion==Long.MAX_VALUE
                || target<1 || reason==null || reason.isBlank() || reason.length()>900 || key==null || !key.matches("[A-Za-z0-9._:-]{8,128}")) throw new TravelFailure(TravelFailure.Kind.INVALID,"委托参数无效，原因最多 900 字符");
        var actor=access.writer(session,username);
        String hash=Digests.sha256((taskId+"\n"+appVersion+"\n"+taskVersion+"\n"+target+"\n"+reason.strip()).getBytes(StandardCharsets.UTF_8));
        var replay=delegations.claim(actor.id(),key,hash);
        if(replay.isPresent()) return replay.get();
        var initial=approvals.assignedTask(taskId,actor.id()).orElseThrow(()->new TravelFailure(TravelFailure.Kind.NOT_FOUND,"任务不存在"));
        delegations.validateTarget(initial,target);
        var application=approvals.lockApplication(initial.applicationId());
        ApprovalRules.requireInReview(application,appVersion);
        var task=ApprovalRules.requireCurrent(application,approvals.lockTasks(application.id()),taskId,actor.id(),taskVersion);
        if(!actor.roleCodes().contains(task.roleCode())) throw new TravelFailure(TravelFailure.Kind.FORBIDDEN,"当前账号缺少节点岗位");
        if(target==application.ownerId() || task.participants().contains(target)) throw ApprovalRules.conflict("受托人不能是申请人或现有组成员");
        var result=new DelegationStore.Result(UUID.randomUUID().toString(),application.id(),taskId,Long.toString(actor.id()),Long.toString(target),appVersion+1,taskVersion+1);
        delegations.transfer(task,actor.id(),target,reason.strip(),result);
        approvals.changeApplication(application,"IN_REVIEW");
        approvals.notify(actor.id(),application.id(),"TASK_DELEGATED",result.operationId());
        approvals.notify(target,application.id(),"TASK_ASSIGNED",result.operationId());
        approvals.notify(application.ownerId(),application.id(),"TASK_DELEGATED",result.operationId());
        delegations.complete(actor.id(),key,result);
        return result;
    }
}
