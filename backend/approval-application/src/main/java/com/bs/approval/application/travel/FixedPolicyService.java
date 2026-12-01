package com.bs.approval.application.travel;

import com.bs.approval.domain.travel.*;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("mysql")
public class FixedPolicyService {
    private final TravelAccess access;
    private final FixedPolicyStore policies;
    private final ApprovalStore approvals;
    private final GroupStore groups;
    public FixedPolicyService(TravelAccess access,FixedPolicyStore policies,ApprovalStore approvals,GroupStore groups) {
        this.access=access; this.policies=policies; this.approvals=approvals; this.groups=groups;
    }
    @Transactional(readOnly=true) public FixedPolicyStore.Configuration current(String session,String username) {
        admin(session,username); return policies.current();
    }
    @Transactional public FixedPolicyStore.Configuration publish(String session,String username,long version,
            List<FixedPolicyStore.Group> configuration,String reason) {
        var actor=access.sessionWriter(session,username);
        if(!actor.roleCodes().contains("SYSTEM_ADMIN")) throw new TravelFailure(TravelFailure.Kind.FORBIDDEN,"需要管理员权限");
        if(version<1 || configuration==null || configuration.size()>3 || reason==null || reason.isBlank() || reason.length()>1000
                || configuration.stream().anyMatch(java.util.Objects::isNull)
                || configuration.stream().map(FixedPolicyStore.Group::roleCode).distinct().count()!=configuration.size()) {
            throw new TravelFailure(TravelFailure.Kind.INVALID,"版本、节点配置或发布原因无效");
        }
        return policies.publish(actor.id(),version,configuration,reason.strip());
    }
    @Transactional(readOnly=true) public List<GroupStore.Vote> votes(String session,String username,String taskId) {
        long actor=access.reader(session,username).id();
        if(approvals.taskView(taskId,actor).isEmpty()) throw new TravelFailure(TravelFailure.Kind.NOT_FOUND,"任务不存在");
        return groups.votes(taskId);
    }
    private void admin(String session,String username) {
        if(!access.reader(session,username).roleCodes().contains("SYSTEM_ADMIN")) throw new TravelFailure(TravelFailure.Kind.FORBIDDEN,"需要管理员权限");
    }
}
